package cn.wordedge.app;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

final class Ui {
    static final int BACKGROUND = 0xfff5f6ef;
    static final int PAPER = 0xffffffff;
    static final int INK = 0xff172821;
    static final int MUTED = 0xff56665e;
    static final int BORDER = 0xffdfe5dc;
    static final int GREEN = 0xff164c3d;
    static final int DARK = 0xff17392e;
    static final int LIME = 0xffcef278;
    static final int TINT = 0xffe9f2df;
    static final int DARK_TEXT = 0xffd1e2d6;

    private Ui() {}

    static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable shape(Context context, int color, int radius, int border) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(context, radius));
        if (border != Color.TRANSPARENT) {
            drawable.setStroke(dp(context, 1), border);
        }
        return drawable;
    }

    static TextView text(Context context, CharSequence value, int size, int color, boolean bold) {
        TextView label = new TextView(context);
        label.setText(value);
        label.setTextSize(size);
        label.setTextColor(color);
        label.setIncludeFontPadding(false);
        label.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        label.setLineSpacing(dp(context, 3), 1);
        return label;
    }

    static Button button(Context context, CharSequence value, int color, int background) {
        Button button = new Button(context, null, android.R.attr.borderlessButtonStyle);
        button.setText(value);
        button.setAllCaps(false);
        button.setTextSize(15);
        button.setGravity(Gravity.CENTER);
        button.setStateListAnimator(null);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(dp(context, 48));
        button.setMinimumHeight(dp(context, 48));
        button.setPadding(dp(context, 14), dp(context, 10), dp(context, 14), dp(context, 10));
        buttonColors(button, color, background);
        return button;
    }

    static void buttonColors(Button button, int color, int background) {
        Context context = button.getContext();
        button.setTextColor(color);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22000000),
                shape(context, background, 14, Color.TRANSPARENT),
                shape(context, Color.WHITE, 14, Color.TRANSPARENT)));
    }

    static Button closeButton(Context context, Runnable close) {
        Button button = button(context, "×", INK, TINT);
        button.setTextSize(25);
        button.setContentDescription(context.getString(R.string.close));
        button.setPadding(0, 0, 0, 0);
        button.setOnClickListener(view -> close.run());
        return button;
    }

    static LinearLayout column(Context context) {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    static LinearLayout.LayoutParams row(Context context, int topMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(context, topMargin);
        return params;
    }

    static Insets safeInsets(WindowInsets insets) {
        return insets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
    }

    static FrameLayout page(Activity activity) {
        Window window = activity.getWindow();
        window.setDecorFitsSystemWindows(false);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(BACKGROUND);

        FrameLayout root = new FrameLayout(activity);
        root.setBackgroundColor(BACKGROUND);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            Insets safe = safeInsets(insets);
            int keyboard = insets.getInsets(WindowInsets.Type.ime()).bottom;
            view.setPadding(safe.left, safe.top, safe.right, Math.max(safe.bottom, keyboard));
            return insets;
        });
        activity.setContentView(root);
        return root;
    }

    static LinearLayout pageColumn(Activity activity, FrameLayout root, int title) {
        int width = Math.min(activity.getResources().getDisplayMetrics().widthPixels,
                dp(activity, 560));
        LinearLayout content = column(activity);
        content.setPadding(dp(activity, 22), dp(activity, 16), dp(activity, 22), dp(activity, 16));
        root.addView(content, new FrameLayout.LayoutParams(width, -1, Gravity.CENTER_HORIZONTAL));

        LinearLayout header = new LinearLayout(activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
        Button back = button(activity, "‹", GREEN, TINT);
        back.setTextSize(29);
        back.setPadding(0, 0, 0, 0);
        back.setContentDescription(activity.getString(R.string.back));
        back.setOnClickListener(view -> activity.finish());
        header.addView(back, new LinearLayout.LayoutParams(dp(activity, 48), dp(activity, 48)));
        TextView name = text(activity, activity.getString(title), 23, INK, true);
        name.setAccessibilityHeading(true);
        LinearLayout.LayoutParams nameParams = new LinearLayout.LayoutParams(0, -2, 1);
        nameParams.setMarginStart(dp(activity, 12));
        header.addView(name, nameParams);
        content.addView(header, row(activity, 0));
        return content;
    }

    static class DismissibleFrame extends FrameLayout {
        private final Runnable close;

        DismissibleFrame(Context context, Runnable close) {
            super(context);
            this.close = close;
            setFocusableInTouchMode(true);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            requestApplyInsets();
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent event) {
            if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                    close.run();
                }
                return true;
            }
            return super.dispatchKeyEvent(event);
        }
    }
}
