package cn.wordedge.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;

public final class PromptActivity extends Activity {
    private static final String EXTRA_WORD = "word";
    private static final String DRAFT = "draft";
    private EditText editor;

    static void open(Context context, WordQuery query) {
        Intent intent = new Intent(context, PromptActivity.class);
        if (query != null) {
            intent.putExtra(EXTRA_WORD, query.display);
        }
        if (!(context instanceof Activity)) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        }
        context.startActivity(intent);
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        showEditor(state);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        showEditor(null);
    }

    private void showEditor(Bundle state) {
        WordQuery query = WordQuery.from(getIntent().getStringExtra(EXTRA_WORD));
        boolean editingTemplate = query == null;
        FrameLayout root = Ui.page(this);
        LinearLayout content = Ui.pageColumn(this, root,
                editingTemplate ? R.string.prompt_template : R.string.prompt_edit_title);
        content.setFocusableInTouchMode(true);

        if (editingTemplate) {
            content.addView(Ui.text(this, getString(R.string.prompt_template_hint),
                    14, Ui.MUTED, false), Ui.row(this, 16));
        }
        editor = new EditText(this);
        editor.setGravity(Gravity.TOP | Gravity.START);
        editor.setTextColor(Ui.INK);
        editor.setTextSize(17);
        editor.setPadding(Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16));
        editor.setBackground(Ui.shape(this, Ui.PAPER, 18, Ui.BORDER));
        editor.setHint(R.string.prompt_input);
        editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        editor.setFilters(new InputFilter[]{new InputFilter.LengthFilter(12_000)});
        String initial = editingTemplate ? Doubao.template(this) : Doubao.promptFor(this, query);
        editor.setText(state == null ? initial : state.getString(DRAFT, initial));
        editor.setSelection(editor.length());

        ScrollView input = new ScrollView(this);
        input.setFillViewport(true);
        input.addView(editor, new FrameLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams inputParams = new LinearLayout.LayoutParams(-1, 0, 1);
        inputParams.topMargin = Ui.dp(this, 14);
        content.addView(input, inputParams);

        LinearLayout actions = new LinearLayout(this);
        if (editingTemplate) {
            Button reset = Ui.button(this, getString(R.string.prompt_reset), Ui.GREEN, Ui.TINT);
            reset.setOnClickListener(view -> {
                editor.setText(Doubao.defaultTemplate(this));
                editor.setSelection(editor.length());
            });
            LinearLayout.LayoutParams resetParams = new LinearLayout.LayoutParams(-2, -2);
            resetParams.setMarginEnd(Ui.dp(this, 8));
            actions.addView(reset, resetParams);
        }
        Button confirm = Ui.button(this,
                getString(editingTemplate ? R.string.prompt_save : R.string.doubao_action),
                Ui.PAPER, Ui.GREEN);
        confirm.setOnClickListener(view -> {
            String draft = editor.getText().toString();
            if (editingTemplate) {
                saveTemplate(draft);
            } else if (draft.trim().isEmpty()) {
                editor.setError(getString(R.string.prompt_empty));
                editor.requestFocus();
            } else if (Doubao.ask(this, draft)) {
                finish();
            }
        });
        actions.addView(confirm, new LinearLayout.LayoutParams(0, -2, 1));
        content.addView(actions, Ui.row(this, 14));
        content.requestFocus();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(DRAFT, editor.getText().toString());
    }

    private void saveTemplate(String draft) {
        Preferences.setShared(this,Preferences.DOUBAO_TEMPLATE,draft.trim().isEmpty()?Doubao.defaultTemplate(this):draft,ok->{
            if(ok)finish();else editor.setError("正在同步或保存失败，请稍后重试");
        });
    }
}
