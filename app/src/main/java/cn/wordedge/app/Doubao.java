package cn.wordedge.app;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.widget.Toast;

final class Doubao {
    private static final String PACKAGE = "com.larus.nova";
    static final String WORD_PLACEHOLDER = "{word}";

    private Doubao() {}

    static boolean isInstalled(Context context) {
        return context.getPackageManager().getLaunchIntentForPackage(PACKAGE) != null;
    }

    static String defaultTemplate(Context context) {
        return context.getString(R.string.doubao_prompt, WORD_PLACEHOLDER);
    }

    static String template(Context context) {
        return Preferences.get(context).getString(Preferences.DOUBAO_TEMPLATE, defaultTemplate(context));
    }

    static String promptFor(Context context, WordQuery query) {
        String template = template(context);
        if (template.contains(WORD_PLACEHOLDER)) {
            return template.replace(WORD_PLACEHOLDER, query.display);
        }
        return template + "\n\n" + context.getString(R.string.doubao_prompt_word, query.display);
    }

    static boolean ask(Context context, WordQuery query) {
        return ask(context, promptFor(context, query));
    }

    static boolean ask(Context context, String prompt) {
        PackageManager packages = context.getPackageManager();
        Intent share = new Intent(Intent.ACTION_SEND)
                .setPackage(PACKAGE)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, prompt);
        if (packages.resolveActivity(share, PackageManager.MATCH_DEFAULT_ONLY) != null) {
            // Starting SEND as a new task can reuse an earlier share and discard the new text.
            Intent target = context instanceof Activity
                    ? share : DoubaoHandoffActivity.intent(context, prompt);
            if (start(context, target)) {
                return true;
            }
        }

        Intent launch = packages.getLaunchIntentForPackage(PACKAGE);
        if (launch == null) {
            Toast.makeText(context, R.string.doubao_missing, Toast.LENGTH_LONG).show();
            return false;
        }
        ClipboardManager clipboard = context.getSystemService(ClipboardManager.class);
        clipboard.setPrimaryClip(ClipData.newPlainText(
                context.getString(R.string.lookup_title), prompt));
        if (start(context, launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) {
            Toast.makeText(context, R.string.doubao_copied, Toast.LENGTH_LONG).show();
            return true;
        }
        Toast.makeText(context, R.string.doubao_open_failed, Toast.LENGTH_LONG).show();
        return false;
    }

    private static boolean start(Context context, Intent intent) {
        try {
            context.startActivity(intent);
            return true;
        } catch (ActivityNotFoundException | SecurityException ignored) {
            return false;
        }
    }
}
