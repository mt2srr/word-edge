package cn.wordedge.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

final class RecordingPlayer {
    record Result(String source, String resource, RecordingOptions.Accent accent, float rate,
                  RecordingCatalog.Clip clip, boolean offline) {
        String encode() {
            try {
                return new JSONObject().put("source", source).put("resource", resource)
                        .put("accent", accent.name()).put("rate", rate).put("offline", offline).toString();
            } catch (JSONException error) {
                throw new IllegalStateException("Invalid playback result", error);
            }
        }
    }

    private record Candidate(RecordingCatalog.Clip clip, boolean local) {}
    private record Sources(RecordingStore store, RecordingStore.Search search, List<Candidate> candidates) {}
    private static RecordingPlayer active;
    private final Context context;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final AudioManager audio;
    private final AudioAttributes attributes = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
    private final Consumer<Integer> status;
    private final Consumer<Result> completed;
    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            cancel();
        }
    };

    private AudioFocusRequest focus;
    private boolean receiver;
    private MediaPlayer media;
    private Speech speech;
    private RecordingStore.Lease lease;
    private int request;
    private int attempt;
    private String text;
    private WordQuery word;
    private String variant;
    private boolean test;
    private boolean ambiguous;
    private float multiplier;
    private float rate;
    private RecordingOptions.Mode mode;
    private Sources sources;
    private int next;
    private long onlineDeadline;
    private boolean searching;
    private boolean triedOnline;

    RecordingPlayer(Context context, Consumer<Integer> status, Consumer<Result> completed) {
        this.context = context.getApplicationContext();
        audio = this.context.getSystemService(AudioManager.class);
        this.status = status;
        this.completed = completed;
    }

    void play(String text, String variant, boolean test, float multiplier) {
        if (active != null) active.cancel();
        active = this;
        int token = ++request;
        this.text = text;
        this.word = WordQuery.from(text);
        this.variant = variant;
        this.test = test;
        this.multiplier = multiplier;
        this.rate = RecordingOptions.speed(context, multiplier);
        mode = RecordingOptions.mode(context);
        sources = null;
        next = 0;
        onlineDeadline = 0;
        ambiguous = false;
        searching = false;
        triedOnline = false;
        if (mode == RecordingOptions.Mode.SYSTEM || word == null) {
            fallback(token);
            return;
        }
        status.accept(R.string.recording_search);
        WordQuery query = word;
        RecordingStore.background(context, () -> candidates(RecordingStore.get(context), query.key, variant, test),
                (result, error) -> {
                    if (!current(token)) return;
                    if (result == null) {
                        fallback(token);
                        return;
                    }
                    sources = result;
                    ambiguous = result.search.ambiguous();
                    if (result.candidates.isEmpty() && result.search.clips().isEmpty()
                            && RecordingOptions.networkAllowed(context)) {
                        discover(token, query, result);
                    } else {
                        nextClip(token);
                    }
                });
    }

    private static Sources candidates(RecordingStore store, String word, String variant, boolean test) {
        RecordingStore.Search search = store.find(word);
        List<Candidate> choices = new ArrayList<>();
        for (RecordingCatalog.Clip clip : store.choose(search, variant, test)) {
            choices.add(new Candidate(clip, store.local(clip)));
        }
        return new Sources(store, search, choices);
    }

    private void discover(int token, WordQuery query, Sources initial) {
        startNetwork();
        searching = true;
        int turn = ++attempt;
        RecordingStore.background(context, () -> {
            initial.store.discover(query, initial.search);
            return candidates(initial.store, query.key, variant, test);
        }, (result, error) -> {
            if (!current(token) || turn != attempt) return;
            searching = false;
            if (result != null) {
                sources = result;
                ambiguous = result.search.ambiguous();
                nextClip(token);
            } else {
                fallback(token);
            }
        });
    }

    private void nextClip(int token) {
        if (!current(token)) return;
        releaseOutput();
        while (sources != null && next < sources.candidates.size()) {
            Candidate item = sources.candidates.get(next++);
            boolean online = !item.local;
            if (online && (!RecordingOptions.networkAllowed(context) || expired())) continue;
            if (online) {
                startNetwork();
                searching = true;
            }
            int turn = ++attempt;
            status.accept(online ? R.string.recording_downloading : R.string.recording_preparing);
            sources.store.fetch(item.clip, online).whenComplete((file, error) -> handler.post(() -> {
                if (!current(token) || turn != attempt) {
                    if (file != null) file.close();
                    return;
                }
                searching = false;
                if (file == null) {
                    if (isStorageFailure(error)) {
                        status.accept(R.string.recording_storage_low);
                        if (mode == RecordingOptions.Mode.HUMAN) {
                            finish(token);
                            return;
                        }
                    }
                    nextClip(token);
                } else {
                    lease = file;
                    human(token, turn, item.clip);
                }
            }));
            return;
        }
        fallback(token);
    }

    private static boolean isStorageFailure(Throwable error) {
        while (error != null) {
            String detail = error.getMessage();
            if (detail != null && (detail.contains("Not enough storage") || detail.contains("ENOSPC"))) return true;
            error = error.getCause();
        }
        return false;
    }

    private boolean expired() {
        return onlineDeadline != 0 && SystemClock.uptimeMillis() >= onlineDeadline;
    }

    private void startNetwork() {
        if (onlineDeadline != 0) return;
        triedOnline = true;
        onlineDeadline = SystemClock.uptimeMillis() + 3000;
        int token = request;
        handler.postAtTime(() -> {
            if (current(token) && searching) {
                searching = false;
                attempt++;
                nextClip(token);
            }
        }, onlineDeadline);
    }

    private void human(int token, int turn, RecordingCatalog.Clip clip) {
        MediaPlayer player = new MediaPlayer();
        media = player;
        status.accept(R.string.recording_preparing);
        try (FileInputStream input = new FileInputStream(lease.file)) {
            player.setAudioAttributes(attributes);
            player.setDataSource(input.getFD());
            player.setOnPreparedListener(ready -> {
                if (!current(token) || media != player) return;
                if (!focus()) {
                    failure(token, R.string.speech_failed);
                    return;
                }
                try {
                    status.accept(R.string.speech_playing);
                    ready.setPlaybackParams(new PlaybackParams().setPitch(1f).setSpeed(rate));
                    ready.start();
                } catch (IllegalStateException | IllegalArgumentException error) {
                    nextClip(token);
                }
            });
            player.setOnCompletionListener(finished -> {
                if (current(token) && media == player) {
                    success(token, new Result("human", clip.id(), clip.accent(), rate, clip, true));
                }
            });
            player.setOnErrorListener((failed, what, extra) -> {
                if (current(token) && media == player) nextClip(token);
                return true;
            });
            player.prepareAsync();
            handler.postDelayed(() -> {
                if (current(token) && turn == attempt && media == player) nextClip(token);
            }, 20000);
        } catch (IOException | RuntimeException error) {
            nextClip(token);
        }
    }

    private void fallback(int token) {
        if (!current(token)) return;
        searching = false;
        releaseOutput();
        if (mode == RecordingOptions.Mode.HUMAN || test && ambiguous) {
            int label = test && ambiguous ? R.string.recording_variant_missing
                    : triedOnline ? R.string.recording_unavailable : R.string.recording_no_human;
            failure(token, label);
            return;
        }
        int turn = ++attempt;
        status.accept(R.string.speech_loading);
        speech = new Speech(context, state -> {
            if (!current(token) || turn != attempt) return;
            if (state != Speech.Status.READY) {
                failure(token, state == Speech.Status.MISSING_ENGINE
                        ? R.string.speech_no_engine : R.string.speech_no_voice);
                return;
            }
            boolean network = speech.voice().isNetworkConnectionRequired();
            if (network && !RecordingOptions.networkAllowed(context) || !focus()) {
                failure(token, R.string.speech_failed);
                return;
            }
            RecordingOptions.Accent accent = RecordingOptions.Accent.from(speech.voice().getLocale());
            String voice = speech.voice().getName();
            status.accept(R.string.speech_playing);
            speech.play(text, multiplier, played -> {
                if (!current(token) || turn != attempt) return;
                if (played) success(token, new Result("tts", voice, accent, rate, null, !network));
                else failure(token, R.string.speech_failed);
            });
        });
        handler.postDelayed(() -> {
            if (current(token) && turn == attempt) failure(token, R.string.speech_failed);
        }, 20000);
    }

    private boolean focus() {
        AudioFocusRequest wanted = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener(change -> {
                    if (change < 0) cancel();
                }, handler)
                .build();
        if (audio.requestAudioFocus(wanted) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false;
        focus = wanted;
        IntentFilter filter = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(noisy, filter, Context.RECEIVER_NOT_EXPORTED);
        else context.registerReceiver(noisy, filter);
        receiver = true;
        return true;
    }

    private void failure(int token, int label) {
        if (!current(token)) return;
        finish(token);
        status.accept(label);
    }

    private void success(int token, Result result) {
        if (!current(token)) return;
        finish(token);
        completed.accept(result);
    }

    private boolean current(int token) {
        return active == this && token == request;
    }

    private void finish(int token) {
        if (!current(token)) return;
        active = null;
        request++;
        handler.removeCallbacksAndMessages(null);
        releaseOutput();
    }

    void cancel() {
        if (active != this) return;
        finish(request);
        status.accept(R.string.recording_cancelled);
    }

    private void releaseOutput() {
        if (media != null) {
            media.release();
            media = null;
        }
        if (speech != null) {
            speech.close();
            speech = null;
        }
        if (focus != null) {
            audio.abandonAudioFocusRequest(focus);
            focus = null;
        }
        if (receiver) {
            context.unregisterReceiver(noisy);
            receiver = false;
        }
        if (lease != null) {
            lease.close();
            lease = null;
        }
    }
}
