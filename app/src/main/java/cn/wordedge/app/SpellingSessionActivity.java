package cn.wordedge.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

public final class SpellingSessionActivity extends Activity {
    private List<SpellingHistory.Card> cards;
    private String date;
    private int kind;
    private LearningEvent.Type type;
    private WordQuery singleWord;
    private StudyPlan.Card task;
    private boolean extra;
    private String session;
    private int index;
    private int correct;
    private int incorrect;
    private int hinted;
    private int revealed;
    private int hints;
    private int plays;
    private final ArrayList<String> audioPlays = new ArrayList<>();
    private StudyPlan.Answer answer;
    private LearningEvent.Result pending;
    private String draft = "";
    private boolean saving;
    private boolean clueReady;
    private boolean chineseClue;
    private LinearLayout page;
    private LinearLayout body;
    private LinearLayout controls;
    private ScrollView scroll;
    private EditText editor;
    private final List<Button> attemptButtons = new ArrayList<>();

    static Intent intent(Context context, String date, int kind, LearningEvent.Type type) {
        return new Intent(context, SpellingSessionActivity.class)
                .putExtra("date", date).putExtra("kind", kind).putExtra("type", type.name());
    }

    static Intent forWord(Context context, String date, int kind, WordQuery word) {
        return intent(context, date, kind, LearningEvent.Type.SPELL).putExtra("word", word.display);
    }

    static Intent forTask(Context context, String date, int kind, StudyPlan.Card task, boolean extra) {
        return intent(context, date, kind, task.type()).putExtra("word", task.word().display)
                .putExtra("task", task.encode()).putExtra(StudyPlan.MORE, extra);
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        date = getIntent().getStringExtra("date");
        kind = getIntent().getIntExtra("kind", SpellingHistory.ALL);
        String mode = getIntent().getStringExtra("type");
        type = mode == null ? LearningEvent.Type.SPELL : LearningEvent.Type.valueOf(mode);
        singleWord = WordQuery.from(getIntent().getStringExtra("word"));
        String scheduled = getIntent().getStringExtra("task");
        task = scheduled == null ? null : StudyPlan.Card.decode(scheduled);
        extra = getIntent().getBooleanExtra(StudyPlan.MORE, false);
        String restoredSession = state == null ? null : state.getString("session");
        session = restoredSession == null ? LearningEvent.requestId() : restoredSession;
        if (state != null) {
            index = state.getInt("index");
            correct = state.getInt("correct");
            incorrect = state.getInt("incorrect");
            hinted = state.getInt("hinted");
            revealed = state.getInt("revealed");
            hints = state.getInt("hints");
            plays = state.getInt("plays");
            ArrayList<String> savedAudio = state.getStringArrayList("audio_plays");
            if (savedAudio != null) audioPlays.addAll(savedAudio);
            draft = state.getString("draft", "");
            String submission = state.getString("pending");
            pending = submission == null ? null : LearningEvent.Result.valueOf(submission);
            ArrayList<String> stored = state.getStringArrayList("cards");
            if (stored != null) {
                cards = new ArrayList<>(stored.size());
                for (String item : stored) {
                    String[] parts = item.split("\n", 2);
                    cards.add(new SpellingHistory.Card(WordQuery.from(parts[1]), Integer.parseInt(parts[0])));
                }
            }
        }

        FrameLayout root = Ui.page(this);
        page = Ui.pageColumn(this, root, type.label);
        page.setFocusableInTouchMode(true);
        scroll = new ScrollView(this);
        body = Ui.column(this);
        scroll.addView(body, new FrameLayout.LayoutParams(-1, -2));
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        controls = Ui.column(this);
        page.addView(controls, Ui.row(this, 0));
        page.requestFocus();
        load();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("session", session);
        state.putInt("index", index);
        state.putInt("correct", correct);
        state.putInt("incorrect", incorrect);
        state.putInt("hinted", hinted);
        state.putInt("revealed", revealed);
        state.putInt("hints", hints);
        state.putInt("plays", plays);
        state.putStringArrayList("audio_plays", audioPlays);
        state.putString("draft", editor == null ? draft : editor.getText().toString());
        state.putString("pending", saving && pending != null ? pending.name() : null);
        if (cards != null) {
            ArrayList<String> stored = new ArrayList<>(cards.size());
            for (SpellingHistory.Card item : cards) stored.add(item.kind + "\n" + item.word.display);
            state.putStringArrayList("cards", stored);
        }
    }

    private void load() {
        clear();
        if (date == null) {
            message(R.string.spelling_empty_group);
            returnButton();
        } else if (cards != null) {
            restoreCard();
        } else if (singleWord != null) {
            cards = List.of(new SpellingHistory.Card(singleWord, kind));
            restoreCard();
        } else {
            message(R.string.wordbook_loading);
            SpellingHistory.listWords(this, date, kind, words -> {
                if (!available()) return;
                if (words == null) {
                    clear();
                    message(R.string.wordbook_failed);
                    controls.addView(button(R.string.study_reload, true, this::load), Ui.row(this, 8));
                } else {
                    cards = type == LearningEvent.Type.CLOZE
                            ? words.stream().filter(item -> Examples.find(item.word.key) != null)
                                    .collect(java.util.stream.Collectors.toList()) : words;
                    restoreCard();
                }
            });
        }
    }

    private void restoreCard() {
        if (index >= cards.size()) {
            showCard();
            return;
        }
        StudyPlan.result(this, attemptId(), stored -> {
            if (!available()) return;
            answer = stored;
            showCard();
            if (answer == null && pending != null) submit(pending, draft);
        });
    }

    private void showCard() {
        clear();
        scroll.scrollTo(0, 0);
        if (cards.isEmpty()) {
            message(type == LearningEvent.Type.CLOZE ? R.string.cloze_empty : R.string.spelling_empty_group);
            returnButton();
            return;
        }
        if (index >= cards.size()) {
            message(getString(R.string.spelling_result, correct + hinted, cards.size()));
            message(getString(R.string.practice_summary, correct, incorrect, hinted, revealed));
            returnButton();
            return;
        }
        SpellingHistory.Card card = cards.get(index);
        message(getString(R.string.spelling_progress, date,
                getString(SpellingHistory.kindLabel(card.kind)), index + 1, cards.size()));
        if (answer != null) {
            showFeedback(card);
            return;
        }

        LinearLayout panel = Ui.column(this);
        int padding = Ui.dp(this, 18);
        panel.setPadding(padding, padding, padding, padding);
        panel.setBackground(Ui.shape(this, Ui.PAPER, 23, Ui.BORDER));
        body.addView(panel, Ui.row(this, 10));
        if (listening()) {
            int position = index;
            PronunciationBar playback = new PronunciationBar(this, card.word.display, true, result -> {
                if (position == index && answer == null) {
                    plays++;
                    audioPlays.add(result.encode());
                    updateEnabled();
                }
            });
            playback.waitForTest();
            panel.addView(playback, Ui.row(this, 0));
            Dictionary.lookup(this, card.word, result -> {
                if (position == index && answer == null && available()) {
                    playback.prepareTest(reading(result.entry), () -> hints = Math.max(hints, 1));
                }
            });
        }
        switch (type) {
            case LISTEN_MEANING -> choices(panel, card);
            case LISTEN_SPELL -> {
                addDefinition(panel, card);
                addEditor();
            }
            case CLOZE -> {
                Examples.Question example = Examples.find(card.word.key);
                if (example == null) {
                    message(R.string.cloze_empty);
                } else {
                    panel.addView(Ui.text(this, example.prompt(), 20, Ui.INK, false), Ui.row(this, 0));
                    panel.addView(Ui.text(this, example.clue(), 15, Ui.MUTED, false), Ui.row(this, 10));
                    clueReady = true;
                    addEditor();
                }
            }
            default -> {
                addDefinition(panel, card);
                addEditor();
            }
        }
        addHint(panel, card);
        if (singleWord == null || task != null) {
            controls.addView(button(R.string.study_task_skip, false, this::skip), Ui.row(this, 8));
        }
        updateEnabled();
    }

    private void addDefinition(LinearLayout panel, SpellingHistory.Card card) {
        TextView clue = Ui.text(this, getString(R.string.lookup_loading), 18, Ui.INK, false);
        panel.addView(clue, Ui.row(this, 0));
        int position = index;
        Dictionary.lookup(this, card.word, result -> {
            if (!available() || position != index || answer != null) return;
            String value = Dictionary.testClue(result.entry, card.word);
            if (value.isEmpty()) {
                clue.setText(result.failed ? R.string.lookup_failed : R.string.lookup_not_found);
                clueReady = singleWord != null && task == null;
            } else {
                chineseClue = !result.entry.translation.trim().isEmpty();
                clue.setText(getString(R.string.practice_definition,
                        getString(type == LearningEvent.Type.LISTEN_SPELL ? R.string.recording_spell_context
                                : chineseClue ? R.string.lookup_chinese : R.string.lookup_english), value));
                clueReady = true;
            }
            updateEnabled();
        });
    }

    private static String reading(Dictionary.Entry entry) {
        if (entry == null) return "";
        String definition = entry.translation.trim();
        if (definition.startsWith("n.")) return "noun";
        if (definition.matches("(?s)^v[ti]?\\..*")) return "verb";
        if (definition.startsWith("adj.") || definition.startsWith("a.")) return "adjective";
        return definition.startsWith("adv.") ? "adverb" : "";
    }

    private void choices(LinearLayout panel, SpellingHistory.Card card) {
        TextView status = Ui.text(this, getString(R.string.lookup_loading), 15, Ui.MUTED, false);
        panel.addView(status, Ui.row(this, 10));
        int position = index;
        Dictionary.choices(this, card.word, options -> {
            if (!available() || position != index || answer != null) return;
            if (options.isEmpty()) {
                status.setText(R.string.practice_no_choices);
                return;
            }
            status.setText(R.string.practice_pick_meaning);
            List<Dictionary.Choice> shuffled = new ArrayList<>(options);
            Collections.shuffle(shuffled, new Random(attemptId().hashCode()));
            for (Dictionary.Choice option : shuffled) {
                Button choice = Ui.button(this, option.text(), Ui.GREEN, Ui.TINT);
                choice.setOnClickListener(view -> submit(
                        option.correct() ? LearningEvent.Result.RIGHT : LearningEvent.Result.WRONG, option.text()));
                panel.addView(choice, Ui.row(this, 8));
                attemptButtons.add(choice);
            }
            Button reveal = button(R.string.spelling_reveal, false, () -> submit(LearningEvent.Result.REVEALED, ""));
            panel.addView(reveal, Ui.row(this, 8));
            attemptButtons.add(reveal);
            clueReady = true;
            updateEnabled();
        });
    }

    private void addHint(LinearLayout panel, SpellingHistory.Card card) {
        if (type == LearningEvent.Type.LISTEN_MEANING) return;
        String expected = expected(card);
        int length = (int) expected.codePoints().filter(Character::isLetter).count();
        TextView hint = Ui.text(this, getString(R.string.spelling_length, length), 13, Ui.MUTED, false);
        hint.setVisibility(hints > 0 ? View.VISIBLE : View.GONE);
        panel.addView(hint, Ui.row(this, 8));
        Button request = button(R.string.study_hint, false, () -> {
            hints = 1;
            hint.setVisibility(View.VISIBLE);
        });
        panel.addView(request, Ui.row(this, 8));
        attemptButtons.add(request);
    }

    private void addEditor() {
        editor = new EditText(this);
        editor.setSingleLine(true);
        editor.setTextSize(18);
        editor.setTextColor(Ui.INK);
        editor.setHint(R.string.spelling_input);
        editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        editor.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        editor.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        editor.setFilters(new InputFilter[]{new InputFilter.LengthFilter(100)});
        editor.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12));
        editor.setBackground(Ui.shape(this, Ui.PAPER, 14, Ui.BORDER));
        editor.setText(draft);
        editor.setSelection(editor.length());
        editor.setOnEditorActionListener((view, action, event) -> {
            if (action == EditorInfo.IME_ACTION_DONE || (event != null && event.getAction() == KeyEvent.ACTION_DOWN
                    && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                check();
                return true;
            }
            return false;
        });
        controls.addView(editor, Ui.row(this, 10));
        LinearLayout row = new LinearLayout(this);
        Button reveal = button(R.string.spelling_reveal, false, () -> submit(LearningEvent.Result.REVEALED,
                editor.getText().toString()));
        Button check = button(type == LearningEvent.Type.CLOZE ? R.string.practice_check : R.string.spelling_check,
                true, this::check);
        row.addView(reveal, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
        params.setMarginStart(Ui.dp(this, 8));
        row.addView(check, params);
        controls.addView(row, Ui.row(this, 8));
        attemptButtons.add(reveal);
        attemptButtons.add(check);
    }

    private boolean listening() {
        return type == LearningEvent.Type.LISTEN_MEANING || type == LearningEvent.Type.LISTEN_SPELL;
    }

    private void updateEnabled() {
        boolean ready = clueReady && (!listening() || plays > 0) && !saving;
        if (editor != null) editor.setEnabled(ready);
        for (Button button : attemptButtons) button.setEnabled(ready);
    }

    private String expected(SpellingHistory.Card card) {
        Examples.Question example = type == LearningEvent.Type.CLOZE ? Examples.find(card.word.key) : null;
        return example == null ? card.word.display : example.answer();
    }

    private void check() {
        if (!clueReady || saving || (listening() && plays == 0)) return;
        String text = editor.getText().toString().trim();
        if (text.isEmpty()) {
            editor.setError(getString(R.string.spelling_enter));
            editor.requestFocus();
            return;
        }
        WordQuery input = WordQuery.from(text);
        WordQuery correct = WordQuery.from(expected(cards.get(index)));
        submit(input != null && input.key.equals(correct.key)
                ? LearningEvent.Result.RIGHT : LearningEvent.Result.WRONG, text);
    }

    private void submit(LearningEvent.Result result, String text) {
        if (saving || answer != null) return;
        saving = true;
        draft = text;
        pending = result == LearningEvent.Result.RIGHT && hints > 0 ? LearningEvent.Result.HINTED : result;
        updateEnabled();
        LearningEvent.Source source = task != null ? LearningEvent.Source.BOOK
                : singleWord == null ? LearningEvent.Source.DATE : LearningEvent.Source.CARD;
        boolean independent = source != LearningEvent.Source.CARD && hints == 0
                && (pending == LearningEvent.Result.RIGHT || pending == LearningEvent.Result.WRONG);
        StudyPlan.Attempt attempt = new StudyPlan.Attempt(attemptId(), cards.get(index).word, source, type,
                pending, hints, plays, independent, text, chineseClue, audioHistory());
        StudyPlan.submit(this, task, extra, attempt, saved -> {
            if (!available()) return;
            saving = false;
            pending = null;
            if (saved == null) {
                updateEnabled();
                Toast.makeText(this, SyncStore.frozen?R.string.sync_write_paused:R.string.study_save_failed, Toast.LENGTH_SHORT).show();
                return;
            }
            if (saved.result() == null) {
                Toast.makeText(this, R.string.practice_task_changed, Toast.LENGTH_SHORT).show();
                finish();
                return;
            }
            if (editor != null) {
                getSystemService(InputMethodManager.class).hideSoftInputFromWindow(editor.getWindowToken(), 0);
            }
            page.requestFocus();
            answer = saved;
            showCard();
        });
    }

    private String audioHistory() {
        if (audioPlays.isEmpty()) return null;
        JSONArray history = new JSONArray();
        try {
            for (String entry : audioPlays) history.put(new JSONObject(entry));
            return history.toString();
        } catch (JSONException error) {
            throw new IllegalStateException("Invalid playback receipt", error);
        }
    }

    private void showFeedback(SpellingHistory.Card card) {
        int label = switch (answer.result()) {
            case RIGHT -> type == LearningEvent.Type.SPELL || type == LearningEvent.Type.LISTEN_SPELL
                    ? R.string.spelling_correct : R.string.practice_correct;
            case WRONG, HARD -> type == LearningEvent.Type.SPELL || type == LearningEvent.Type.LISTEN_SPELL
                    ? R.string.spelling_incorrect : R.string.practice_wrong;
            case HINTED -> R.string.practice_hinted;
            case REVEALED -> R.string.spelling_answer;
        };
        message(label);
        body.addView(Ui.text(this, expected(card), 32, Ui.INK, true), Ui.row(this, 8));
        if (answer.nextDue() > 0) {
            message(getString(R.string.study_next_review, Memory.timeLabel(answer.nextDue())));
        }
        if (answer.audioHistory() != null) showAudioSource(card.word, answer.audioHistory());
        if (type == LearningEvent.Type.LISTEN_MEANING) {
            int position = index;
            Dictionary.lookup(this, card.word, result -> {
                if (position == index && available() && answer != null && result.entry != null) {
                    message(result.entry.translation.trim().isEmpty() ? result.entry.definition : result.entry.translation);
                }
            });
        }
        if (singleWord != null) {
            returnButton();
        } else {
            controls.addView(button(index + 1 == cards.size() ? R.string.spelling_finish : R.string.spelling_next,
                    true, this::advance), Ui.row(this, 10));
        }
    }

    private void showAudioSource(WordQuery word, String history) {
        try {
            JSONArray receipts = new JSONArray(history);
            JSONObject receipt = receipts.optJSONObject(receipts.length() - 1);
            if (receipt == null) return;
            String resource = receipt.optString("resource");
            if (!"human".equals(receipt.optString("source"))) {
                message(R.string.recording_tts);
                return;
            }
            StudyPlan.Answer submitted = answer;
            RecordingStore.background(this, () -> {
                RecordingStore store = RecordingStore.get(this);
                for (RecordingCatalog.Clip clip : store.find(word.key).clips()) {
                    if (resource.equals(clip.id())) return clip;
                }
                return store.catalog.clip(resource);
            }, (clip, error) -> {
                if (answer != submitted || clip == null || !available()) return;
                LinearLayout detail = Ui.column(this);
                body.addView(button(R.string.recording_source, false, () -> {
                    if (detail.getChildCount() == 0) PronunciationBar.attribution(detail, clip);
                    detail.setVisibility(detail.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
                }), Ui.row(this, 8));
                detail.setVisibility(View.GONE);
                body.addView(detail, Ui.row(this, 4));
            });
        } catch (JSONException ignored) {
            // Existing answers still display when older source details cannot be read.
        }
    }

    private void advance() {
        switch (answer.result()) {
            case RIGHT -> correct++;
            case WRONG, HARD -> incorrect++;
            case HINTED -> hinted++;
            case REVEALED -> revealed++;
        }
        next();
    }

    private void skip() {
        if (saving) return;
        if (task != null) finish(); else next();
    }

    private void next() {
        index++;
        answer = null;
        draft = "";
        hints = 0;
        plays = 0;
        audioPlays.clear();
        showCard();
    }

    private String attemptId() {
        return "practice/" + session + "/" + index;
    }

    private boolean available() {
        return !isFinishing() && !isDestroyed();
    }

    private void clear() {
        body.removeAllViews();
        controls.removeAllViews();
        attemptButtons.clear();
        editor = null;
        clueReady = false;
        chineseClue = false;
    }

    private Button button(int label, boolean primary, Runnable click) {
        Button button = Ui.button(this, getString(label), primary ? Ui.PAPER : Ui.GREEN,
                primary ? Ui.GREEN : Ui.TINT);
        button.setOnClickListener(view -> click.run());
        return button;
    }

    private void message(int label) {
        message(getString(label));
    }

    private void message(String text) {
        body.addView(Ui.text(this, text, 16, Ui.MUTED, false), Ui.row(this, 14));
    }

    private void returnButton() {
        controls.addView(button(singleWord == null ? R.string.spelling_return : R.string.spelling_return_to_study,
                true, this::finish), Ui.row(this, 10));
    }
}
