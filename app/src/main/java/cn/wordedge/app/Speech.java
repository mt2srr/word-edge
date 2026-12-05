package cn.wordedge.app;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.provider.Settings;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

final class Speech implements AutoCloseable {
    enum Status { LOADING, READY, MISSING_ENGINE, MISSING_VOICE }

    private final Context context;
    private final Consumer<Status> listener;
    private final TextToSpeech engine;
    private Status status = Status.LOADING;
    private List<Voice> voices = List.of();
    private Voice voice;
    private String utterance;
    private Consumer<Boolean> playback;
    private boolean closed;

    Speech(Context context, Consumer<Status> listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
        String selected = Preferences.get(context).getString(Preferences.SPEECH_ENGINE, null);
        engine = new TextToSpeech(this.context, code ->
                this.context.getMainExecutor().execute(() -> initialized(code)), selected);
    }

    private void initialized(int result) {
        if (closed) return;
        if (result != TextToSpeech.SUCCESS) {
            status = Status.MISSING_ENGINE;
            notifyReady();
            return;
        }

        Set<Voice> available = engine.getVoices();
        List<Voice> english = new ArrayList<>();
        if (available != null) {
            for (Voice item : available) {
                if ("en".equals(item.getLocale().getLanguage())
                        && (item.getFeatures() == null
                            || !item.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED))) {
                    english.add(item);
                }
            }
        }
        english.sort(Comparator.comparing(Voice::isNetworkConnectionRequired)
                .thenComparing(voice -> !Locale.US.equals(voice.getLocale()))
                .thenComparing(Voice::getName));
        voices = List.copyOf(english);
        String preferred = Preferences.get(context).getString(Preferences.SPEECH_VOICE, "");
        for (Voice item : english) {
            if (item.getName().equals(preferred) && engine.setVoice(item) == TextToSpeech.SUCCESS) {
                voice = item;
                break;
            }
        }
        if (voice == null) {
            for (Voice item : english) {
                if (engine.setVoice(item) == TextToSpeech.SUCCESS) {
                    voice = item;
                    break;
                }
            }
        }
        status = voice == null ? Status.MISSING_VOICE : Status.READY;
        engine.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) {}
            @Override public void onDone(String id) { report(id, true); }
            @Override public void onError(String id) { report(id, false); }
            @Override public void onError(String id, int errorCode) { report(id, false); }
            @Override public void onStop(String id, boolean interrupted) { report(id, false); }
        });
        notifyReady();
    }

    private void notifyReady() {
        Preferences.get(context).edit().putBoolean(Preferences.SPEECH_AVAILABLE, status == Status.READY)
                .putBoolean(Preferences.SPEECH_NEEDS_NETWORK, voice != null && voice.isNetworkConnectionRequired())
                .apply();
        listener.accept(status);
    }

    static boolean available(Context context) {
        return Preferences.get(context).getBoolean(Preferences.SPEECH_AVAILABLE, false)
                && (!Preferences.get(context).getBoolean(Preferences.SPEECH_NEEDS_NETWORK, false)
                    || RecordingOptions.networkAllowed(context));
    }

    Status status() {
        return status;
    }

    List<Voice> voices() {
        return voices;
    }

    Voice voice() {
        return voice;
    }

    List<TextToSpeech.EngineInfo> engines() {
        return engine.getEngines();
    }

    void play(String text, float scale, Consumer<Boolean> completed) {
        if (closed || status != Status.READY) {
            completed.accept(false);
            return;
        }
        String id = LearningEvent.requestId();
        utterance = id;
        playback = completed;
        float rate = Preferences.get(context).getInt(Preferences.SPEECH_SPEED, 100) / 100f;
        if (engine.setSpeechRate(rate * scale) != TextToSpeech.SUCCESS
                || engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) {
            report(id, false);
        }
    }

    private void report(String id, boolean success) {
        context.getMainExecutor().execute(() -> {
            if (!closed && id.equals(utterance)) {
                Consumer<Boolean> callback = playback;
                utterance = null;
                playback = null;
                callback.accept(success);
            }
        });
    }

    @Override
    public void close() {
        closed = true;
        utterance = null;
        playback = null;
        engine.stop();
        engine.shutdown();
    }

    static String voiceLabel(Context context, Voice voice) {
        return context.getString(R.string.speech_voice_label,
                voice.getLocale().getDisplayName(Locale.SIMPLIFIED_CHINESE), voice.getName(),
                context.getString(voice.isNetworkConnectionRequired() ? R.string.speech_network : R.string.speech_offline));
    }

    static void installVoice(Context context) {
        Intent install = new Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA);
        String selected = Preferences.get(context).getString(Preferences.SPEECH_ENGINE, null);
        if (selected != null) install.setPackage(selected);
        if (launch(context, install)) return;
        if (launch(context, new Intent("com.android.settings.TTS_SETTINGS"))) return;
        launch(context, new Intent(Settings.ACTION_SETTINGS));
    }

    private static boolean launch(Context context, Intent intent) {
        if (!(context instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(intent);
            return true;
        } catch (ActivityNotFoundException | SecurityException ignored) {
            return false;
        }
    }
}
