package cn.wordedge.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

@SuppressLint("ViewConstructor")
final class PronunciationBar extends LinearLayout {
    private final String text;
    private final boolean test;
    private final Consumer<RecordingPlayer.Result> played;
    private final TextView status;
    private final LinearLayout detail;
    private final Button variants;
    private final Button source;
    private final Button normal;
    private final Button slow;
    private final RecordingPlayer player;
    private List<String> readings = List.of();
    private String variant = "";
    private RecordingCatalog.Clip recording;
    private Runnable sourceViewed;

    PronunciationBar(Context context, String text, boolean test, Consumer<RecordingPlayer.Result> played) {
        super(context);
        this.text = text;
        this.test = test;
        this.played = played;
        setOrientation(VERTICAL);
        LinearLayout row = new LinearLayout(context);
        normal = addButton(row, R.string.speech_play, () -> request(1));
        slow = addButton(row, R.string.speech_slow, () -> request(0.72f));
        if (!(context instanceof SpeechSettingsActivity)) {
            addButton(row, R.string.speech_settings, () -> launch(context, new Intent(context, SpeechSettingsActivity.class)));
        }
        addView(row, Ui.row(context, 0));
        status = Ui.text(context, "", 13, Ui.MUTED, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setVisibility(GONE);
        addView(status, Ui.row(context, 6));

        LinearLayout options = new LinearLayout(context);
        variants = addButton(options, R.string.recording_variants, this::pickReading);
        variants.setVisibility(GONE);
        source = addButton(options, R.string.recording_source, this::toggleSource);
        source.setVisibility(GONE);
        addView(options, Ui.row(context, 6));
        detail = Ui.column(context);
        detail.setVisibility(GONE);
        addView(detail, Ui.row(context, 6));
        player = new RecordingPlayer(context, this::setStatus, this::completed);
    }

    void prepareTest(String reading, Runnable onSourceViewed) {
        variant = reading;
        sourceViewed = onSourceViewed;
        normal.setEnabled(true);
        slow.setEnabled(true);
    }

    void waitForTest() {
        normal.setEnabled(false);
        slow.setEnabled(false);
    }

    private Button addButton(LinearLayout row, int label, Runnable click) {
        Context context = getContext();
        Button button = Ui.button(context, context.getString(label), Ui.GREEN, Ui.TINT);
        button.setTextSize(13);
        button.setPadding(Ui.dp(context, 4), Ui.dp(context, 8), Ui.dp(context, 4), Ui.dp(context, 8));
        button.setOnClickListener(view -> click.run());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
        if (row.getChildCount() > 0) params.setMarginStart(Ui.dp(context, 6));
        row.addView(button, params);
        return button;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (!test && getContext() instanceof Activity && RecordingOptions.mode(getContext()) != RecordingOptions.Mode.SYSTEM) {
            WordQuery word = WordQuery.from(text);
            if (word == null) return;
            RecordingStore.background(getContext(), () -> {
                Set<String> choices = new LinkedHashSet<>();
                for (RecordingCatalog.Clip clip : RecordingStore.get(getContext()).find(word.key).clips()) {
                    if (!clip.variant().isEmpty()) choices.add(clip.variant());
                }
                return List.copyOf(choices);
            }, (found, error) -> {
                if (!isAttachedToWindow() || found == null) return;
                readings = found;
                variants.setVisibility(found.size() > 1 ? VISIBLE : GONE);
            });
        }
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility != VISIBLE && player != null) player.cancel();
    }

    @Override
    protected void onDetachedFromWindow() {
        player.cancel();
        super.onDetachedFromWindow();
    }

    private void pickReading() {
        String[] labels = new String[readings.size()];
        for (int index = 0; index < readings.size(); index++) {
            labels[index] = readingLabel(getContext(), readings.get(index));
        }
        new AlertDialog.Builder(getContext()).setTitle(R.string.recording_variants)
                .setItems(labels, (dialog, index) -> {
                    variant = readings.get(index);
                    request(1);
                }).show();
    }

    private static String readingLabel(Context context, String value) {
        return switch (value) {
            case "noun" -> context.getString(R.string.recording_noun);
            case "verb" -> context.getString(R.string.recording_verb);
            case "adjective" -> context.getString(R.string.recording_adjective);
            case "adverb" -> context.getString(R.string.recording_adverb);
            case "past" -> context.getString(R.string.recording_past);
            case "present" -> context.getString(R.string.recording_present);
            default -> value.startsWith("etymology ") ? context.getString(R.string.recording_reading_number,
                    value.substring("etymology ".length())) : value;
        };
    }

    private void request(float scale) {
        detail.setVisibility(GONE);
        source.setVisibility(GONE);
        recording = null;
        player.play(text, variant, test, scale);
    }

    private void completed(RecordingPlayer.Result result) {
        Context context = getContext();
        status.setText(context.getString(R.string.recording_result,
                context.getString(result.clip() == null ? R.string.recording_tts : R.string.recording_person),
                context.getString(result.accent().label),
                context.getString(result.offline() ? R.string.speech_offline : R.string.speech_network)));
        status.setVisibility(VISIBLE);
        recording = result.clip();
        source.setVisibility(recording == null ? GONE : VISIBLE);
        if (played != null) played.accept(result);
    }

    private void setStatus(int label) {
        status.setText(label);
        status.setVisibility(VISIBLE);
    }

    private void toggleSource() {
        if (recording == null) return;
        if (detail.getVisibility() == VISIBLE) {
            detail.setVisibility(GONE);
        } else {
            if (sourceViewed != null) sourceViewed.run();
            detail.removeAllViews();
            attribution(detail, recording);
            detail.setVisibility(VISIBLE);
        }
    }

    static void attribution(LinearLayout target, RecordingCatalog.Clip clip) {
        Context context = target.getContext();
        TextView text = Ui.text(context, context.getString(R.string.recording_attribution,
                clip.title(), clip.author(), clip.license(), clip.version(), clip.licenseUrl(), clip.page()),
                13, Ui.MUTED, false);
        text.setTextIsSelectable(true);
        target.addView(text, Ui.row(context, 6));
        Button page = Ui.button(context, context.getString(R.string.recording_open_page), Ui.GREEN, Ui.TINT);
        page.setOnClickListener(view -> launch(context, new Intent(Intent.ACTION_VIEW, Uri.parse(clip.page()))));
        target.addView(page, Ui.row(context, 6));
    }

    private static void launch(Context context, Intent intent) {
        if (!(context instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(intent);
        } catch (android.content.ActivityNotFoundException error) {
            android.widget.Toast.makeText(context, R.string.recording_no_browser, android.widget.Toast.LENGTH_SHORT).show();
        }
    }
}
