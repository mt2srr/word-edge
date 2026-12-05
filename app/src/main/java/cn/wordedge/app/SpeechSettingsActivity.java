package cn.wordedge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.function.IntConsumer;

public final class SpeechSettingsActivity extends Activity {
    private LinearLayout content;
    private TextView status;
    private Button engine;
    private Button voice;
    private Button mode;
    private Button accent;
    private Button network;
    private Button other;
    private Button cache;
    private Speech speech;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        FrameLayout root = Ui.page(this);
        LinearLayout page = Ui.pageColumn(this, root, R.string.speech_settings);
        ScrollView scroll = new ScrollView(this);
        content = Ui.column(this);
        scroll.addView(content);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        mode = addButton(R.string.recording_mode, this::chooseMode);
        accent = addButton(R.string.recording_accent, this::chooseAccent);
        network = addButton(R.string.recording_network, this::chooseNetwork);
        other = addButton(R.string.recording_other, this::chooseOther);
        addButton(R.string.recording_packs, () -> startActivity(new Intent(this, RecordingPacksActivity.class)));
        cache = addButton(R.string.recording_cache_value, this::chooseCache);
        addButton(R.string.recording_clear, this::clearCache);
        content.addView(new PronunciationBar(this, "hello", false, null), Ui.row(this, 12));
        status = Ui.text(this, "", 15, Ui.MUTED, false);
        content.addView(status, Ui.row(this, 16));
        engine = addButton(R.string.speech_engine, this::chooseEngine);
        voice = addButton(R.string.speech_voice, this::chooseVoice);
        addButton(R.string.speech_speed, this::chooseSpeed);
        addButton(R.string.speech_install, () -> Speech.installVoice(this));
        updateRecordingSettings();
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateRecordingSettings();
        connect();
    }

    @Override
    protected void onPause() {
        disconnect();
        super.onPause();
    }

    private Button addButton(int label, Runnable click) {
        Button button = Ui.button(this, getString(label), Ui.GREEN, Ui.TINT);
        button.setOnClickListener(view -> click.run());
        content.addView(button, Ui.row(this, 10));
        return button;
    }

    private void updateRecordingSettings() {
        mode.setText(getString(R.string.recording_mode_value, getString(RecordingOptions.mode(this).label)));
        accent.setText(getString(R.string.recording_accent_value, getString(RecordingOptions.accent(this).label)));
        network.setText(getString(R.string.recording_network_value,
                getString(RecordingOptions.mobile(this) ? R.string.recording_mobile : R.string.recording_wifi)));
        other.setText(RecordingOptions.otherAccents(this) ? R.string.recording_other : R.string.recording_only_accent);
        cache.setText(getString(R.string.recording_cache_value,
                Preferences.get(this).getInt(RecordingOptions.CACHE_MIB, RecordingOptions.DEFAULT_CACHE_MIB)));
    }

    private void chooseMode() {
        RecordingOptions.Mode[] modes = RecordingOptions.Mode.values();
        choose(R.string.recording_mode, new int[]{R.string.recording_prefer, R.string.recording_human,
                R.string.recording_system}, RecordingOptions.mode(this).ordinal(), index ->
                Preferences.get(this).edit().putString(RecordingOptions.MODE, modes[index].name()).apply());
    }

    private void chooseAccent() {
        RecordingOptions.Accent[] accents = {RecordingOptions.Accent.US, RecordingOptions.Accent.GB};
        choose(R.string.recording_accent, new int[]{R.string.recording_us, R.string.recording_gb},
                RecordingOptions.accent(this) == RecordingOptions.Accent.GB ? 1 : 0,
                index -> Preferences.get(this).edit().putString(RecordingOptions.ACCENT, accents[index].name()).apply());
    }

    private void chooseNetwork() {
        choose(R.string.recording_network, new int[]{R.string.recording_wifi, R.string.recording_mobile},
                RecordingOptions.mobile(this) ? 1 : 0, index -> {
                    Preferences.get(this).edit().putBoolean(RecordingOptions.MOBILE, index == 1).apply();
                    RecordingStore.background(this, () -> {
                        RecordingPacks.reschedule(RecordingStore.get(this), true);
                        return null;
                    }, (ignored, error) -> {});
                });
    }

    private void chooseOther() {
        choose(R.string.recording_accent, new int[]{R.string.recording_other, R.string.recording_only_accent},
                RecordingOptions.otherAccents(this) ? 0 : 1,
                index -> Preferences.get(this).edit().putBoolean(RecordingOptions.OTHER_ACCENTS, index == 0).apply());
    }

    private void choose(int title, int[] resources, int selected, IntConsumer change) {
        String[] labels = new String[resources.length];
        for (int i = 0; i < resources.length; i++) labels[i] = getString(resources[i]);
        new AlertDialog.Builder(this).setTitle(title).setSingleChoiceItems(labels, selected, (dialog, index) -> {
            change.accept(index);
            updateRecordingSettings();
            dialog.dismiss();
        }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void chooseCache() {
        int[] limits = {32, 64, 128, 256, 512};
        String[] labels = new String[limits.length];
        int selected = 2;
        for (int i = 0; i < labels.length; i++) {
            labels[i] = getString(R.string.recording_cache_value, limits[i]);
            if (RecordingOptions.cacheLimit(this) == limits[i] * 1024L * 1024L) selected = i;
        }
        new AlertDialog.Builder(this).setTitle(R.string.recording_cache).setSingleChoiceItems(labels, selected,
                (dialog, index) -> {
                    Preferences.get(this).edit().putInt(RecordingOptions.CACHE_MIB, limits[index]).apply();
                    RecordingStore.WORK.execute(() -> RecordingStore.get(this).trim());
                    updateRecordingSettings();
                    dialog.dismiss();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void clearCache() {
        RecordingStore.background(this, () -> {
            RecordingStore.get(this).clearTemporary();
            return null;
        }, (ignored, error) -> {
            if (!isFinishing() && !isDestroyed()) {
                Toast.makeText(this, error == null ? R.string.recording_cleared : R.string.recording_pack_error,
                        Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void connect() {
        disconnect();
        status.setText(R.string.speech_loading);
        engine.setEnabled(false);
        voice.setEnabled(false);
        speech = new Speech(this, state -> {
            engine.setEnabled(!speech.engines().isEmpty());
            voice.setEnabled(!speech.voices().isEmpty());
            if (state == Speech.Status.READY) {
                status.setText(Speech.voiceLabel(this, speech.voice()));
            } else {
                status.setText(state == Speech.Status.MISSING_ENGINE
                        ? R.string.speech_no_engine : R.string.speech_no_voice);
            }
        });
    }

    private void disconnect() {
        if (speech != null) {
            speech.close();
            speech = null;
        }
    }

    private void chooseEngine() {
        List<TextToSpeech.EngineInfo> engines = speech.engines();
        String[] labels = new String[engines.size() + 1];
        labels[0] = getString(R.string.speech_system_engine);
        for (int index = 0; index < engines.size(); index++) labels[index + 1] = engines.get(index).label;
        new AlertDialog.Builder(this).setTitle(R.string.speech_engine).setItems(labels, (dialog, index) -> {
            Preferences.get(this).edit()
                    .putString(Preferences.SPEECH_ENGINE, index == 0 ? null : engines.get(index - 1).name)
                    .remove(Preferences.SPEECH_VOICE).apply();
            connect();
        }).show();
    }

    private void chooseVoice() {
        List<Voice> voices = speech.voices();
        String[] labels = new String[voices.size()];
        for (int index = 0; index < labels.length; index++) labels[index] = Speech.voiceLabel(this, voices.get(index));
        new AlertDialog.Builder(this).setTitle(R.string.speech_voice).setItems(labels, (dialog, index) -> {
            Preferences.get(this).edit().putString(Preferences.SPEECH_VOICE, voices.get(index).getName()).apply();
            connect();
        }).show();
    }

    private void chooseSpeed() {
        int[] rates = {80, 100, 120};
        String[] labels = new String[rates.length];
        for (int index = 0; index < labels.length; index++) {
            labels[index] = getString(R.string.speech_speed_label, rates[index]);
        }
        int current = Preferences.get(this).getInt(Preferences.SPEECH_SPEED, 100);
        new AlertDialog.Builder(this).setTitle(R.string.speech_speed)
                .setSingleChoiceItems(labels, current == 80 ? 0 : current == 120 ? 2 : 1, (dialog, index) -> {
                    Preferences.get(this).edit().putInt(Preferences.SPEECH_SPEED, rates[index]).apply();
                    dialog.dismiss();
                }).show();
    }
}
