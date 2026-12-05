package cn.wordedge.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Toast;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class StudySessionActivity extends Activity {
    private final List<StudyPlan.Card> trail = new ArrayList<>();
    private final Map<String, StudyPlan.Answer> answers = new HashMap<>();
    private final Set<String> skipped = new HashSet<>();
    private final Map<String,String> attemptIds = new HashMap<>();
    private final Handler timer = new Handler(Looper.getMainLooper());
    private final Runnable nextCheck = this::loadNext;

    private LinearLayout body;
    private LinearLayout actions;
    private ScrollView scroll;
    private StudyPlan.Card card;
    private Dictionary.Result meaning;
    private WordHistory.Details details;
    private String books;
    private int index;
    private int hintLevel;
    private int remaining;
    private int shortStart;
    private boolean extra;
    private boolean loading;
    private boolean submitting;
    private boolean spellingOpen;
    private boolean waiting;
    private boolean active;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        FrameLayout root = Ui.page(this);
        LinearLayout page = Ui.pageColumn(this, root, R.string.study_title);
        scroll = new StudyScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        body = Ui.column(this);
        scroll.addView(body, new FrameLayout.LayoutParams(-1, -2));
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        actions = Ui.column(this);
        page.addView(actions, Ui.row(this, 0));
        extra = getIntent().getBooleanExtra(StudyPlan.MORE, false);
        if (state != null) {
            Bundle storedIds=state.getBundle("attempt_ids");
            if(storedIds!=null)for(String key:storedIds.keySet())attemptIds.put(key,storedIds.getString(key));
            index = state.getInt("index");
            hintLevel = state.getInt("hint");
            remaining = state.getInt("remaining");
            shortStart = state.getInt("short_start");
            extra = state.getBoolean("extra");
            List<String> stored = state.getStringArrayList("trail");
            if (stored != null) {
                for (String task : stored) trail.add(StudyPlan.Card.decode(task));
            }
            List<String> omitted = state.getStringArrayList("skipped");
            if (omitted != null) skipped.addAll(omitted);
        }
        restore();
    }

    @Override
    protected void onResume() {
        super.onResume();
        active = true;
        boolean returnedFromPractice = spellingOpen;
        spellingOpen = false;
        if (returnedFromPractice && card != null && card.type() != LearningEvent.Type.RECALL
                && !answers.containsKey(card.id())) {
            StudyPlan.Card current = card;
            StudyPlan.result(this, current.id(), answer -> {
                if (card == current && available() && answer != null) {
                    answers.put(current.id(), answer);
                    showCard();
                }
            });
        } else if (waiting && !loading) {
            loadNext();
        }
    }

    @Override
    protected void onPause() {
        active = false;
        timer.removeCallbacks(nextCheck);
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        Bundle storedIds=new Bundle();attemptIds.forEach(storedIds::putString);state.putBundle("attempt_ids",storedIds);
        ArrayList<String> stored = new ArrayList<>(trail.size());
        for (StudyPlan.Card item : trail) stored.add(item.encode());
        state.putStringArrayList("trail", stored);
        state.putStringArrayList("skipped", new ArrayList<>(skipped));
        state.putInt("index", index);
        state.putInt("hint", hintLevel);
        state.putInt("remaining", remaining);
        state.putInt("short_start", shortStart);
        state.putBoolean("extra", extra);
    }

    private void restore() {
        if (trail.isEmpty()) {
            loadNext();
            return;
        }
        showLoading();
        StudyPlan.results(this, List.copyOf(trail), stored -> {
            if (!available()) return;
            loading = false;
            if (stored == null) {
                loadFailed(this::restore);
                return;
            }
            answers.putAll(stored);
            if (index < trail.size()) startCard(); else loadNext();
        });
    }

    private void loadNext() {
        timer.removeCallbacks(nextCheck);
        waiting = false;
        showLoading();
        Set<String> excluded = new HashSet<>(skipped);
        for (StudyPlan.Card item : trail) excluded.add(item.id());
        Set<String> capped = new HashSet<>();
        Map<String, Integer> shortCounts = new HashMap<>();
        for (int position = shortStart; position < trail.size(); position++) {
            StudyPlan.Card item = trail.get(position);
            if ((item.revision() > 0 || item.supplement()) && item.shortTerm()
                    && answers.containsKey(item.id())) {
                if (shortCounts.merge(item.word().key, 1, Integer::sum) >= 2) capped.add(item.word().key);
            }
        }
        int reviewStreak = 0;
        for (int position = trail.size() - 1; position >= 0 && trail.get(position).revision() >= 0; position--) {
            reviewStreak++;
        }
        StudyPlan.load(this, ExamBook.selected(this), StudyPlan.goal(this), extra, reviewStreak,
                excluded, capped, day -> {
            if (!available()) return;
            loading = false;
            if (day == null) {
                loadFailed(this::loadNext);
            } else if (day.queue().isEmpty()) {
                showWaiting(day);
            } else {
                index = trail.size();
                trail.add(day.queue().get(0));
                remaining = day.queue().size() - 1;
                hintLevel = 0;
                startCard();
            }
        });
    }

    private void showLoading() {
        loading = true;
        card = null;
        clear();
        message(getString(R.string.study_loading));
    }

    private void loadFailed(Runnable retry) {
        clear();
        message(getString(R.string.study_load_failed));
        action(R.string.study_reload, true, retry);
    }

    private void showWaiting(StudyPlan.Day day) {
        clear();
        if (day.shortBlocked() > 0) {
            action(R.string.study_more_short, true, () -> {
                shortStart = trail.size();
                loadNext();
            });
        }
        if (day.overLimit() > 0) {
            message(getString(R.string.study_review_limit));
            action(R.string.study_more, true, () -> {
                extra = true;
                loadNext();
            });
        }
        if (day.nextShortAt() > 0) {
            waiting = true;
            message(getString(R.string.study_next_ready, Memory.timeLabel(day.nextShortAt())));
            if (active) timer.postDelayed(nextCheck, Math.max(250, day.nextShortAt() - System.currentTimeMillis()));
        } else if (day.shortBlocked() == 0 && day.overLimit() == 0) {
            message(getString(R.string.study_complete));
        }
        if (!trail.isEmpty()) {
            action(R.string.study_back_card, false, () -> {
                timer.removeCallbacks(nextCheck);
                waiting = false;
                index = trail.size() - 1;
                startCard();
            });
        }
        action(waiting ? R.string.study_later : R.string.study_return, false, this::finish);
    }

    private void startCard() {
        card = trail.get(index);
        meaning = null;
        details = null;
        books = null;
        scroll.scrollTo(0, 0);
        showCard();
        StudyPlan.Card current = card;
        Dictionary.lookup(this, current.word(), result -> {
            if (card != current || !available()) return;
            meaning = result;
            showCard();
            String key = result.entry == null ? current.word().key : result.entry.key;
            ExamBook.labels(this, key, labels -> {
                if (card == current && available()) {
                    books = labels;
                    showCard();
                }
            });
        });
        WordHistory.get(this, current.word(), history -> {
            if (card == current && available()) {
                details = history;
                showCard();
            }
        });
    }

    private void showCard() {
        clear();
        StudyPlan.Answer answer = answers.get(card.id());
        boolean recall = card.type() == LearningEvent.Type.RECALL;
        int label = card.isNew() ? R.string.study_card_new : R.string.study_card_review;
        message(getString(R.string.study_card_progress, getString(label), index + 1, trail.size() + remaining));
        LinearLayout panel = Ui.column(this);
        int padding = Ui.dp(this, 20);
        panel.setPadding(padding, padding, padding, padding);
        panel.setBackground(Ui.shape(this, Ui.PAPER, 24, Ui.BORDER));
        body.addView(panel, Ui.row(this, 10));

        if (!recall && answer == null) {
            panel.addView(Ui.text(this, getString(card.type().label), 23, Ui.INK, true), Ui.row(this, 0));
            panel.addView(Ui.text(this, getString(card.phase().label), 14, Ui.GREEN, true), Ui.row(this, 8));
            action(R.string.study_task_ready, true, this::openSpelling);
            action(R.string.study_task_skip, false, this::skipCard);
            return;
        }

        LinearLayout heading = new LinearLayout(this);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        heading.addView(Ui.text(this, card.word().display, 36, Ui.INK, true),
                new LinearLayout.LayoutParams(0, -2, 1));
        Button spelling = button(R.string.study_swipe_spelling, false, this::openSpelling);
        spelling.setTextSize(13);
        heading.addView(spelling, new LinearLayout.LayoutParams(-2, -2));
        panel.addView(heading, Ui.row(this, 0));
        Memory.Phase phase = answer != null && answer.phase() != null ? answer.phase() : card.phase();
        panel.addView(Ui.text(this, getString(phase.label), 14, Ui.GREEN, true), Ui.row(this, 8));
        if (details != null) {
            panel.addView(Ui.text(this, getString(R.string.lookup_count, details.entry().lookupCount),
                    13, Ui.MUTED, false), Ui.row(this, 6));
        }
        if (books != null) panel.addView(Ui.text(this, books, 13, Ui.MUTED, false), Ui.row(this, 6));

        if (answer != null) {
            showDefinition(panel);
            panel.addView(Ui.text(this, getString(answer.result().label), 15, Ui.GREEN, true), Ui.row(this, 12));
            if (answer.nextDue() > 0) {
                panel.addView(Ui.text(this, getString(R.string.study_next_review, Memory.timeLabel(answer.nextDue())),
                        14, Ui.GREEN, true), Ui.row(this, 8));
            }
            action(index + 1 == trail.size() && remaining == 0 ? R.string.study_done : R.string.study_next,
                    true, this::advance);
        } else if (hintLevel == 0) {
            ratings(new Rating(R.string.study_know, LearningEvent.Result.RIGHT),
                    new Rating(R.string.study_uncertain, LearningEvent.Result.HARD),
                    new Rating(R.string.study_unknown, LearningEvent.Result.WRONG));
            action(R.string.study_hint, false, () -> showHint(1));
        } else {
            if (hintLevel < 3) {
                panel.addView(Ui.text(this, getString(R.string.study_hint_title), 13, Ui.GREEN, true), Ui.row(this, 14));
                panel.addView(Ui.text(this, hint(), 16, Ui.INK, false), Ui.row(this, 8));
                panel.addView(button(hintLevel == 1 ? R.string.study_more_hint : R.string.study_reveal,
                        false, () -> showHint(hintLevel + 1)), Ui.row(this, 10));
                ratings(new Rating(R.string.study_recalled, LearningEvent.Result.HINTED),
                        new Rating(R.string.study_forgot, LearningEvent.Result.WRONG));
            } else {
                showDefinition(panel);
                action(R.string.study_recalled_reveal, true, () -> submit(LearningEvent.Result.REVEALED));
            }
        }
    }

    private record Rating(int label, LearningEvent.Result result) {}

    private void ratings(Rating... items) {
        LinearLayout row = new LinearLayout(this);
        for (int position = 0; position < items.length; position++) {
            Rating item = items[position];
            Button button = button(item.label(), position == 0, () -> submit(item.result()));
            button.setPadding(Ui.dp(this, 5), Ui.dp(this, 8), Ui.dp(this, 5), Ui.dp(this, 8));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
            if (position != 0) params.setMarginStart(Ui.dp(this, 6));
            row.addView(button, params);
        }
        actions.addView(row, Ui.row(this, 8));
    }

    private void showHint(int level) {
        hintLevel = level;
        showCard();
    }

    private String hint() {
        if (meaning == null) return getString(R.string.lookup_loading);
        Dictionary.Entry entry = meaning.entry;
        if (entry != null) {
            if (hintLevel == 1 && !entry.phonetic.isEmpty()) return "/" + entry.phonetic + "/";
            String definition = entry.definition.trim();
            if (hintLevel == 2 && !definition.isEmpty()) return definition.split("\n", 2)[0];
        }
        Examples.Question example = Examples.find(card.word().key);
        if (hintLevel == 2 && example != null) return example.prompt();
        return getString(R.string.study_hint_unavailable);
    }

    private void showDefinition(LinearLayout panel) {
        Dictionary.Entry entry = meaning == null ? null : meaning.entry;
        String text = entry == null ? getString(meaning == null ? R.string.lookup_loading : R.string.lookup_not_found)
                : entry.translation.isEmpty() ? entry.definition : entry.translation;
        panel.addView(Ui.text(this, text, 17, Ui.INK, false), Ui.row(this, 14));
        if (entry != null && !entry.phonetic.isEmpty()) {
            panel.addView(Ui.text(this, "/" + entry.phonetic + "/", 14, Ui.MUTED, false), Ui.row(this, 6));
        }
        Examples.Question example = Examples.find(card.word().key);
        if (example != null) {
            panel.addView(Ui.text(this, example.prompt().replace("___", example.answer()), 15, Ui.MUTED, false),
                    Ui.row(this, 8));
        }
        String mnemonic = Examples.mnemonic(card.word().key);
        if (!mnemonic.isEmpty()) {
            panel.addView(Ui.text(this, mnemonic, 14, Ui.MUTED, false), Ui.row(this, 8));
        }
        panel.addView(new PronunciationBar(this, card.word().display, false, null), Ui.row(this, 10));
        panel.addView(button(R.string.doubao_action, false, () -> Doubao.ask(this, card.word())), Ui.row(this, 8));
    }

    private void submit(LearningEvent.Result result) {
        if (!canNavigate() || answers.containsKey(card.id())) return;
        submitting = true;
        showCard();
        StudyPlan.Card current = card;
        boolean hasMeaning = meaning != null && !Dictionary.testClue(meaning.entry, current.word()).isEmpty();
        StudyPlan.Attempt attempt = new StudyPlan.Attempt(attemptIds.computeIfAbsent(current.id(),key->LearningEvent.requestId()), current.word(), LearningEvent.Source.BOOK,
                current.type(), result, hintLevel, 0, hintLevel == 0, null, hasMeaning);
        StudyPlan.submit(this, current, extra, attempt, answer -> {
            if (!available() || card != current) return;
            submitting = false;
            if (answer == null) {
                Toast.makeText(this, SyncStore.frozen?R.string.sync_write_paused:R.string.study_save_failed, Toast.LENGTH_SHORT).show();
            } else if (answer.result() == null) {
                skipCard();
                return;
            } else {
                answers.put(current.id(), answer);
            }
            showCard();
        });
    }

    private void advance() {
        index++;
        if (index < trail.size()) startCard(); else loadNext();
    }

    private void skipCard() {
        skipped.add(card.id());
        trail.remove(index);
        loadNext();
    }

    private boolean available() {
        return !isFinishing() && !isDestroyed();
    }

    private boolean canNavigate() {
        return card != null && !loading && !submitting && !spellingOpen;
    }

    private void openSpelling() {
        if (!canNavigate()) return;
        spellingOpen = true;
        String date = LocalDate.now().toString();
        int kind = card.isNew() ? SpellingHistory.NEW : SpellingHistory.REVIEW;
        Intent intent = card.type() != LearningEvent.Type.RECALL && !answers.containsKey(card.id())
                ? SpellingSessionActivity.forTask(this, date, kind, card, extra)
                : SpellingSessionActivity.forWord(this, date, kind, card.word());
        startActivity(intent);
    }

    private void clear() {
        body.removeAllViews();
        actions.removeAllViews();
    }

    private void message(String text) {
        body.addView(Ui.text(this, text, 15, Ui.MUTED, true), Ui.row(this, 18));
    }

    private Button button(int label, boolean primary, Runnable tap) {
        Button button = Ui.button(this, getString(label), primary ? Ui.PAPER : Ui.GREEN,
                primary ? Ui.GREEN : Ui.TINT);
        button.setEnabled(!submitting);
        button.setOnClickListener(view -> tap.run());
        return button;
    }

    private void action(int label, boolean primary, Runnable tap) {
        actions.addView(button(label, primary, tap), Ui.row(this, 8));
    }

    private final class StudyScrollView extends ScrollView {
        private final int touchSlop;
        private final int swipeDistance;
        private boolean tracking;
        private float startX;
        private float startY;

        StudyScrollView(Context context) {
            super(context);
            touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
            swipeDistance = Math.max(Ui.dp(context, 56), touchSlop * 4);
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                startX = event.getX();
                startY = event.getY();
                tracking = canNavigate();
            } else if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN) {
                tracking = false;
            } else if (tracking && action == MotionEvent.ACTION_MOVE) {
                float dx = Math.abs(event.getX() - startX);
                float dy = Math.abs(event.getY() - startY);
                if (dy > touchSlop && dy > dx) tracking = false;
            } else if (tracking && action == MotionEvent.ACTION_UP) {
                tracking = false;
                float dx = event.getX() - startX;
                float distance = Math.abs(dx);
                float dy = Math.abs(event.getY() - startY);
                if (distance >= swipeDistance && dy <= distance * 0.6f && canNavigate()) {
                    MotionEvent cancel = MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel);
                    cancel.recycle();
                    if (dx < 0) {
                        openSpelling();
                    } else if (index > 0) {
                        index--;
                        startCard();
                    }
                    return true;
                }
            }
            return super.dispatchTouchEvent(event) || tracking;
        }
    }
}
