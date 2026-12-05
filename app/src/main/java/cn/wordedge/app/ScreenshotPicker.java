package cn.wordedge.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.mlkit.vision.text.Text;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Matcher;

final class ScreenshotPicker extends Ui.DismissibleFrame {
    private final TextView prompt;
    private final Page page;

    ScreenshotPicker(Context context, Bitmap screenshot, Consumer<WordQuery> choose, Runnable close) {
        super(context, close);
        page = new Page(context, screenshot, choose);
        addView(page, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout controls = new LinearLayout(context);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        controls.setPadding(Ui.dp(context, 16), Ui.dp(context, 5),
                Ui.dp(context, 5), Ui.dp(context, 5));
        controls.setBackground(Ui.shape(context, Ui.PAPER, 20, Ui.BORDER));
        controls.setElevation(Ui.dp(context, 6));
        controls.setClickable(true);
        prompt = Ui.text(context, context.getString(R.string.recognizing), 14, Ui.INK, true);
        prompt.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        prompt.setSingleLine(true);
        prompt.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams promptParams = new LinearLayout.LayoutParams(-2, -2);
        promptParams.setMarginEnd(Ui.dp(context, 12));
        controls.addView(prompt, promptParams);
        controls.addView(Ui.closeButton(context, close), new LinearLayout.LayoutParams(
                Ui.dp(context, 48), Ui.dp(context, 48)));
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                -2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        addView(controls, params);
        setOnApplyWindowInsetsListener((view, insets) -> {
            Insets safe = Ui.safeInsets(insets);
            params.leftMargin = safe.left + Ui.dp(context, 10);
            params.rightMargin = safe.right + Ui.dp(context, 10);
            params.bottomMargin = safe.bottom + Ui.dp(context, 12);
            controls.setLayoutParams(params);
            return insets;
        });
    }

    void showWords(Text result) {
        List<Target> targets = new ArrayList<>();
        for (Text.TextBlock block : result.getTextBlocks()) {
            for (Text.Line line : block.getLines()) {
                for (Text.Element element : line.getElements()) {
                    addTargets(element, targets);
                }
            }
        }
        page.targets = targets;
        page.invalidate();
        prompt.setText(targets.isEmpty() ? R.string.no_words : R.string.pick_word);
    }

    private static void addTargets(Text.Element element, List<Target> targets) {
        Rect bounds = element.getBoundingBox();
        String text = element.getText();
        if (bounds == null || bounds.isEmpty() || text.isEmpty()) {
            return;
        }
        Matcher matcher = WordQuery.TOKEN.matcher(text);
        while (matcher.find()) {
            WordQuery query = WordQuery.from(matcher.group());
            if (query == null) {
                continue;
            }
            float left = bounds.left + (float) bounds.width() * matcher.start() / text.length();
            float right = bounds.left + (float) bounds.width() * matcher.end() / text.length();
            targets.add(new Target(new RectF(left, bounds.top, right, bounds.bottom), query));
        }
    }

    private static final class Target {
        final RectF bounds;
        final WordQuery query;

        Target(RectF bounds, WordQuery query) {
            this.bounds = bounds;
            this.query = query;
        }
    }

    private static final class Page extends View {
        private final Bitmap screenshot;
        private final Rect bitmapBounds;
        private final Consumer<WordQuery> choose;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int[] location = new int[2];
        private final int slop;
        private final float touchPadding;
        private List<Target> targets = List.of();
        private float downX;
        private float downY;

        Page(Context context, Bitmap screenshot, Consumer<WordQuery> choose) {
            super(context);
            this.screenshot = screenshot;
            this.choose = choose;
            bitmapBounds = new Rect(0, 0, screenshot.getWidth(), screenshot.getHeight());
            slop = ViewConfiguration.get(context).getScaledTouchSlop();
            touchPadding = Ui.dp(context, 7);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            getLocationOnScreen(location);
            canvas.save();
            canvas.translate(-location[0], -location[1]);
            paint.setColor(Color.WHITE);
            paint.setStyle(Paint.Style.FILL);
            canvas.drawBitmap(screenshot, null, bitmapBounds, paint);
            canvas.drawColor(0x30071c13);
            float radius = Ui.dp(getContext(), 3);
            float padding = Ui.dp(getContext(), 1);
            for (Target target : targets) {
                RectF bounds = target.bounds;
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0x65bff16a);
                canvas.drawRoundRect(bounds.left - padding, bounds.top - padding,
                        bounds.right + padding, bounds.bottom + padding, radius, radius, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(padding);
                paint.setColor(0xe16aab4c);
                canvas.drawRoundRect(bounds.left - padding, bounds.top - padding,
                        bounds.right + padding, bounds.bottom + padding, radius, radius, paint);
            }
            canvas.restore();
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getRawX();
                    downY = event.getRawY();
                    return true;
                case MotionEvent.ACTION_UP:
                    float x = event.getRawX();
                    float y = event.getRawY();
                    if (Math.abs(x - downX) <= slop && Math.abs(y - downY) <= slop) {
                        Target target = findWord(x, y);
                        if (target != null) {
                            performClick();
                            choose.accept(target.query);
                        }
                    }
                    return true;
                default:
                    return true;
            }
        }

        @Override
        public boolean performClick() {
            super.performClick();
            return true;
        }

        private Target findWord(float x, float y) {
            Target best = null;
            float closest = touchPadding * touchPadding;
            float nearestCenter = Float.MAX_VALUE;
            for (Target target : targets) {
                RectF bounds = target.bounds;
                float dx = Math.max(0, Math.max(bounds.left - x, x - bounds.right));
                float dy = Math.max(0, Math.max(bounds.top - y, y - bounds.bottom));
                float distance = dx * dx + dy * dy;
                float center = Math.abs(bounds.centerX() - x) + Math.abs(bounds.centerY() - y);
                if (distance < closest || (distance == closest && center < nearestCenter)) {
                    best = target;
                    closest = distance;
                    nearestCenter = center;
                }
            }
            return best;
        }
    }
}
