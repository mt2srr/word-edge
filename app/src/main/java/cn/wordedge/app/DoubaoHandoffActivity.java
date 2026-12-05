package cn.wordedge.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

public final class DoubaoHandoffActivity extends Activity {
    static Intent intent(Context context, String prompt) {
        return new Intent(context, DoubaoHandoffActivity.class)
                .putExtra(Intent.EXTRA_TEXT, prompt)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        String prompt = getIntent().getStringExtra(Intent.EXTRA_TEXT);
        if (state == null && prompt != null) {
            Doubao.ask(this, prompt);
        }
        finish();
    }
}
