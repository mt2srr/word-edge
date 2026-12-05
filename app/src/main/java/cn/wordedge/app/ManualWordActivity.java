package cn.wordedge.app;

import android.app.Activity;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

public final class ManualWordActivity extends Activity {
    private FrameLayout root;
    private EditText input;
    private Button submit;
    private TextView status;
    private LookupSheet sheet;
    private WordQuery pending;
    private String requestId;
    private boolean saving;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        root = Ui.page(this);
        LinearLayout page = Ui.pageColumn(this, root, R.string.entry_input);
        input = new EditText(this);
        input.setHint(R.string.entry_hint);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(100)});
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        input.setOnEditorActionListener((view, action, event) -> {
            if (action == EditorInfo.IME_ACTION_DONE) {
                submit();
                return true;
            }
            return false;
        });
        page.addView(input, Ui.row(this, 20));
        submit = Ui.button(this, getString(R.string.entry_submit), Ui.PAPER, Ui.GREEN);
        submit.setOnClickListener(view -> submit());
        page.addView(submit, Ui.row(this, 12));
        status = Ui.text(this, "", 14, Ui.MUTED, false);
        page.addView(status, Ui.row(this, 10));
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                if (!saving && sheet == null) {
                    boolean invalid = !text.toString().trim().isEmpty() && WordQuery.from(text) == null;
                    status.setText(invalid ? getString(R.string.entry_invalid) : "");
                }
                updateSubmit();
            }
            @Override public void afterTextChanged(Editable text) {}
        });
        if (state != null) {
            input.setText(state.getString("draft", ""));
            pending = WordQuery.from(state.getString("word"));
            requestId = state.getString("request");
            Bundle sheetState = state.getBundle("sheet");
            if (pending != null && sheetState != null) {
                showResult(null, sheetState);
            } else if (pending != null && state.getBoolean("saving")) {
                save();
            }
        }
        updateSubmit();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("draft", input.getText().toString());
        state.putString("word", pending == null ? null : pending.display);
        state.putString("request", requestId);
        state.putBoolean("saving", saving);
        if (sheet != null) state.putBundle("sheet", sheet.saveState());
    }

    private void updateSubmit() {
        submit.setEnabled(!saving && sheet == null && WordQuery.from(input.getText()) != null);
    }

    private void submit() {
        if (saving || sheet != null) return;
        WordQuery query = WordQuery.from(input.getText());
        if (query == null) {
            input.setError(getString(R.string.entry_invalid));
            return;
        }
        if (pending == null || !query.key.equals(pending.key)) {
            pending = query;
            requestId = LearningEvent.requestId();
        }
        save();
    }

    private void save() {
        saving = true;
        updateSubmit();
        input.setEnabled(false);
        status.setText(R.string.entry_saving);
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(input.getWindowToken(), 0);
        WordHistory.join(this, pending, requestId, LearningEvent.Source.MANUAL, result -> {
            if (isFinishing() || isDestroyed()) return;
            saving = false;
            if (result == null) {
                status.setText(SyncStore.frozen?R.string.sync_write_paused:R.string.study_save_failed);
                submit.setText(R.string.study_reload);
                input.setEnabled(true);
                updateSubmit();
            } else {
                status.setText("");
                showResult(result, null);
            }
        });
    }

    private void showResult(WordHistory.Details result, Bundle state) {
        sheet = new LookupSheet(this, pending, this::closeResult, null, false, state);
        if (result != null) sheet.initialJoin(result);
        root.addView(sheet, new FrameLayout.LayoutParams(-1, -1));
        sheet.requestFocus();
    }

    private void closeResult() {
        root.removeView(sheet);
        sheet = null;
        pending = null;
        requestId = null;
        submit.setText(R.string.entry_submit);
        input.setEnabled(true);
        updateSubmit();
    }
}
