package cn.wordedge.app;

import android.accessibilityservice.AccessibilityService;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Insets;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Button;
import android.widget.Toast;

import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;

public final class WordPickerService extends AccessibilityService {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final BroadcastReceiver screenEvents = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                resetSession();
                hideEdge();
            } else {
                showEdge();
            }
        }
    };
    private final SharedPreferences.OnSharedPreferenceChangeListener settings = (prefs, key) -> {
        if (Preferences.SHOW_EDGE.equals(key)) {
            if (prefs.getBoolean(Preferences.SHOW_EDGE, true)) {
                showEdge();
            } else {
                resetSession();
                hideEdge();
            }
        }
    };

    private WindowManager windows;
    private SharedPreferences preferences;
    private TextRecognizer recognizer;
    private Button edge;
    private View overlay;
    private boolean connected;
    private boolean selecting;
    private long session;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        if (!connected) {
            connected = true;
            windows = getSystemService(WindowManager.class);
            preferences = Preferences.get(this);
            preferences.registerOnSharedPreferenceChangeListener(settings);
            IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_SCREEN_ON);
            filter.addAction(Intent.ACTION_USER_PRESENT);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(screenEvents, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(screenEvents, filter);
            }
        }
        showEdge();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Screenshots are requested only by a tap on the edge button.
    }

    @Override
    public void onInterrupt() {
        finishSession();
    }

    @Override
    public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        resetSession();
        hideEdge();
        showEdge();
    }

    @Override
    public boolean onUnbind(Intent intent) {
        disconnect();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        disconnect();
        super.onDestroy();
    }

    private void disconnect() {
        if (!connected) {
            return;
        }
        connected = false;
        resetSession();
        hideEdge();
        preferences.unregisterOnSharedPreferenceChangeListener(settings);
        unregisterReceiver(screenEvents);
        if (recognizer != null) {
            recognizer.close();
            recognizer = null;
        }
    }

    private void showEdge() {
        if (!connected || edge != null || selecting
                || !preferences.getBoolean(Preferences.SHOW_EDGE, true)
                || !getSystemService(PowerManager.class).isInteractive()
                || getSystemService(KeyguardManager.class).isKeyguardLocked()) {
            return;
        }

        Button button = Ui.button(this, "Aa", Ui.LIME, Ui.GREEN);
        button.setTextSize(17);
        button.setPadding(0, 0, 0, 0);
        button.setContentDescription(getString(R.string.edge_button));
        button.setElevation(Ui.dp(this, 4));
        button.setOnClickListener(view -> beginSelection());
        WindowManager.LayoutParams params = layout(Ui.dp(this, 48), Ui.dp(this, 52),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, getString(R.string.edge_button));
        positionEdge(params);
        button.setOnTouchListener(new EdgeDrag(params));
        if (attach(button, params)) {
            edge = button;
        }
    }

    private void hideEdge() {
        if (edge != null) {
            windows.removeViewImmediate(edge);
            edge = null;
        }
    }

    private void beginSelection() {
        if (!connected || selecting) {
            return;
        }
        selecting = true;
        long current = ++session;
        hideEdge();
        // Give the display time to remove our edge button from the next screenshot.
        handler.postDelayed(() -> capture(current, true), 140);
        handler.postDelayed(() -> {
            if (isCurrent(current)) {
                showError(R.string.recognition_failed);
            }
        }, 15_000);
    }

    private void capture(long current, boolean retry) {
        if (!isCurrent(current)) {
            return;
        }
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
                @Override
                public void onSuccess(ScreenshotResult result) {
                    receiveScreenshot(current, result);
                }

                @Override
                public void onFailure(int errorCode) {
                    if (!isCurrent(current)) {
                        return;
                    }
                    if (retry && errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                        handler.postDelayed(() -> capture(current, false), 350);
                    } else {
                        showError(R.string.capture_failed);
                    }
                }
            });
        } catch (SecurityException | IllegalStateException exception) {
            showError(R.string.capture_failed);
        }
    }

    private void receiveScreenshot(long current, ScreenshotResult result) {
        Bitmap snapshot;
        try (HardwareBuffer buffer = result.getHardwareBuffer()) {
            if (!isCurrent(current)) {
                return;
            }
            Bitmap hardware = Bitmap.wrapHardwareBuffer(buffer, result.getColorSpace());
            if (hardware == null) {
                showError(R.string.capture_failed);
                return;
            }
            try {
                snapshot = hardware.copy(Bitmap.Config.ARGB_8888, false);
            } finally {
                hardware.recycle();
            }
        } catch (IllegalArgumentException | IllegalStateException exception) {
            showError(R.string.capture_failed);
            return;
        }
        if (snapshot == null) {
            showError(R.string.capture_failed);
            return;
        }

        ScreenshotPicker picker = new ScreenshotPicker(this, snapshot,
                query -> showLookup(current, query), this::finishSession);
        if (!showOverlay(picker, getString(R.string.pick_word))) {
            showError(R.string.capture_failed);
            return;
        }
        if (recognizer == null) {
            recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
        }
        recognizer.process(InputImage.fromBitmap(snapshot, 0))
                .addOnSuccessListener(getMainExecutor(), text -> {
                    if (isCurrent(current)) {
                        handler.removeCallbacksAndMessages(null);
                        picker.showWords(text);
                    }
                })
                .addOnFailureListener(getMainExecutor(), error -> {
                    if (isCurrent(current)) {
                        showError(R.string.recognition_failed);
                    }
                });
    }

    private void showLookup(long current, WordQuery query) {
        if (!isCurrent(current)) {
            return;
        }
        try {
            startActivity(ProcessTextActivity.screenIntent(this, query));
            finishSession();
        } catch (SecurityException | android.content.ActivityNotFoundException error) {
            hideOverlay();
            boolean automatic = preferences.getBoolean(Preferences.OPEN_DOUBAO, false);
            LookupSheet lookup = new LookupSheet(this, query, this::finishSession,
                    LearningEvent.Source.SCREEN, automatic, null);
            if (!showOverlay(lookup, getString(R.string.lookup_title))) finishSession();
        }
    }

    private boolean isCurrent(long current) {
        return connected && selecting && current == session;
    }

    private void showError(int message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        finishSession();
    }

    private void finishSession() {
        resetSession();
        showEdge();
    }

    private void resetSession() {
        selecting = false;
        session++;
        handler.removeCallbacksAndMessages(null);
        hideOverlay();
    }

    private boolean showOverlay(View view, String title) {
        WindowMetrics metrics = windows.getCurrentWindowMetrics();
        Rect bounds = metrics.getBounds();
        Insets insets = Ui.safeInsets(metrics.getWindowInsets());
        WindowManager.LayoutParams params = layout(
                bounds.width() - insets.left - insets.right,
                bounds.height() - insets.top - insets.bottom,
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM, title);
        params.x = insets.left;
        params.y = insets.top;
        if (!attach(view, params)) {
            return false;
        }
        overlay = view;
        view.requestFocus();
        return true;
    }

    private void hideOverlay() {
        if (overlay != null) {
            windows.removeViewImmediate(overlay);
            overlay = null;
        }
    }

    private boolean attach(View view, WindowManager.LayoutParams params) {
        try {
            windows.addView(view, params);
            return true;
        } catch (WindowManager.BadTokenException | WindowManager.InvalidDisplayException error) {
            Log.w("WordPickerService", "Unable to attach an accessibility overlay", error);
            return false;
        }
    }

    private static WindowManager.LayoutParams layout(int width, int height, int flags, String title) {
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(width, height,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                flags | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        params.setFitInsetsTypes(0);
        params.setTitle(title);
        return params;
    }

    private Rect edgeLimits(WindowManager.LayoutParams params) {
        WindowMetrics metrics = windows.getCurrentWindowMetrics();
        Insets insets = Ui.safeInsets(metrics.getWindowInsets());
        Rect bounds = metrics.getBounds();
        return new Rect(insets.left, insets.top,
                Math.max(insets.left, bounds.width() - insets.right - params.width),
                Math.max(insets.top, bounds.height() - insets.bottom - params.height));
    }

    private void positionEdge(WindowManager.LayoutParams params) {
        Rect limits = edgeLimits(params);
        params.x = preferences.getBoolean(Preferences.EDGE_LEFT, false) ? limits.left : limits.right;
        float height = preferences.getFloat(Preferences.EDGE_HEIGHT, 0.46f);
        params.y = limits.top + Math.round(limits.height() * height);
    }

    private static int clamp(int value, int low, int high) {
        return Math.max(low, Math.min(value, high));
    }

    private final class EdgeDrag implements View.OnTouchListener {
        private final WindowManager.LayoutParams params;
        private final int slop = ViewConfiguration.get(WordPickerService.this).getScaledTouchSlop();
        private float startX;
        private float startY;
        private int originalX;
        private int originalY;
        private boolean dragging;

        EdgeDrag(WindowManager.LayoutParams params) {
            this.params = params;
        }

        @Override
        public boolean onTouch(View view, MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    startX = event.getRawX();
                    startY = event.getRawY();
                    originalX = params.x;
                    originalY = params.y;
                    dragging = false;
                    view.setPressed(true);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = event.getRawX() - startX;
                    float dy = event.getRawY() - startY;
                    if (dragging || Math.abs(dx) > slop || Math.abs(dy) > slop) {
                        dragging = true;
                        view.setPressed(false);
                        Rect limits = edgeLimits(params);
                        params.x = clamp(originalX + Math.round(dx), limits.left, limits.right);
                        params.y = clamp(originalY + Math.round(dy), limits.top, limits.bottom);
                        windows.updateViewLayout(view, params);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    view.setPressed(false);
                    if (dragging) {
                        Rect limits = edgeLimits(params);
                        boolean left = params.x < limits.centerX();
                        float height = limits.height() == 0 ? 0.46f
                                : (float) (params.y - limits.top) / limits.height();
                        preferences.edit().putBoolean(Preferences.EDGE_LEFT, left)
                                .putFloat(Preferences.EDGE_HEIGHT, height).apply();
                        positionEdge(params);
                        windows.updateViewLayout(view, params);
                    } else {
                        view.performClick();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    view.setPressed(false);
                    positionEdge(params);
                    windows.updateViewLayout(view, params);
                    return true;
                default:
                    return true;
            }
        }
    }
}
