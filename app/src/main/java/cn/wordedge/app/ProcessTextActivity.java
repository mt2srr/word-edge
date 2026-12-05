package cn.wordedge.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;

public final class ProcessTextActivity extends Activity {
    private LookupSheet sheet;

    static Intent screenIntent(Context context, WordQuery word) {
        return new Intent(context, ProcessTextActivity.class).setAction(Intent.ACTION_PROCESS_TEXT)
                .putExtra(Intent.EXTRA_PROCESS_TEXT, word.display)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setDecorFitsSystemWindows(false);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        showSelection(getIntent(), savedInstanceState == null ? null : savedInstanceState.getBundle("sheet"));
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        showSelection(intent, null);
    }

    private void showSelection(Intent intent, Bundle sheetState) {
        if (!Intent.ACTION_PROCESS_TEXT.equals(intent.getAction())) {
            finish();
            return;
        }
        CharSequence selection = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT);
        WordQuery query = WordQuery.from(selection);
        boolean automatic = Preferences.get(this).getBoolean(Preferences.OPEN_DOUBAO, false);
        sheet = new LookupSheet(this, query, this::finish, LearningEvent.Source.SCREEN, automatic, sheetState);
        setContentView(sheet);
        sheet.requestFocus();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (sheet != null) state.putBundle("sheet", sheet.saveState());
    }
}
