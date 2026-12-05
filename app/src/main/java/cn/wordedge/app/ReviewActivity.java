package cn.wordedge.app;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

public final class ReviewActivity extends Activity {
    private static final String INDEX = "index";
    private static final String REVEALED = "revealed";
    private static final String WORD = "word";
    private List<WordHistory.Entry> cards = List.of();
    private ScrollView scroll;
    private LinearLayout body;
    private int index;
    private boolean revealed;
    private String requestId;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        index = state == null ? 0 : state.getInt(INDEX);
        revealed = state != null && state.getBoolean(REVEALED);
        String restoredRequest = state == null ? null : state.getString("request");
        requestId = restoredRequest == null ? LearningEvent.requestId() : restoredRequest;
        String restoreWord = state == null ? null : state.getString(WORD);
        FrameLayout root = Ui.page(this);
        LinearLayout content = Ui.pageColumn(this, root, R.string.review_title);
        scroll = new ScrollView(this);
        body = Ui.column(this);
        scroll.addView(body, new FrameLayout.LayoutParams(-1, -2));
        content.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        showMessage(R.string.wordbook_loading);
        WordHistory.list(this, true, entries -> {
            if (isDestroyed()) {
                return;
            }
            body.removeAllViews();
            if (entries == null) {
                showMessage(R.string.wordbook_failed);
            } else {
                cards = entries;
                restorePosition(restoreWord);
                if (state == null || index >= cards.size()) {
                    showCard();
                } else {
                    StudyPlan.result(this, requestId, result -> {
                        if (isDestroyed() || isFinishing()) return;
                        if (result == null) showCard(); else advance();
                    });
                }
            }
        });
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(INDEX, index);
        outState.putBoolean(REVEALED, revealed);
        outState.putString("request", requestId);
        if (index < cards.size()) {
            outState.putString(WORD, cards.get(index).key);
        }
    }

    private void restorePosition(String key) {
        if (key == null) {
            return;
        }
        for (int position = 0; position < cards.size(); position++) {
            if (key.equals(cards.get(position).key)) {
                index = position;
                return;
            }
        }
        revealed = false;
    }

    private void showCard() {
        body.removeAllViews();
        scroll.scrollTo(0, 0);
        if (cards.isEmpty()) {
            showMessage(R.string.wordbook_empty_saved);
            return;
        }
        if (index >= cards.size()) {
            body.addView(Ui.text(this, getString(R.string.review_complete, cards.size()),
                    23, Ui.INK, true), Ui.row(this, 22));
            Button back = Ui.button(this, getString(R.string.review_return), Ui.PAPER, Ui.GREEN);
            back.setOnClickListener(view -> finish());
            body.addView(back, Ui.row(this, 16));
            return;
        }

        WordHistory.Entry entry = cards.get(index);
        TextView progress = Ui.text(this, getString(R.string.review_progress, index + 1, cards.size()),
                14, Ui.MUTED, true);
        body.addView(progress, Ui.row(this, 18));
        LinearLayout card = Ui.column(this);
        int inset = Ui.dp(this, 20);
        card.setPadding(inset, inset, inset, inset);
        card.setBackground(Ui.shape(this, Ui.PAPER, 24, Ui.BORDER));
        body.addView(card, Ui.row(this, 10));
        card.addView(Ui.text(this, entry.word, 32, Ui.INK, true), Ui.row(this, 0));
        card.addView(Ui.text(this, getString(R.string.lookup_count, entry.lookupCount),
                13, Ui.MUTED, false), Ui.row(this, 8));

        TextView answer = Ui.text(this, "", 17, Ui.INK, false);
        answer.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        answer.setVisibility(View.GONE);
        Button reveal = Ui.button(this, getString(R.string.review_reveal), Ui.GREEN, Ui.TINT);
        reveal.setOnClickListener(view -> reveal(entry, reveal, answer));
        card.addView(reveal, Ui.row(this, 18));
        card.addView(answer, Ui.row(this, 18));
        if (revealed) {
            reveal(entry, reveal, answer);
        }

        Button remembered = Ui.button(this, getString(R.string.review_remembered), Ui.PAPER, Ui.GREEN);
        Button next = Ui.button(this, getString(index + 1 == cards.size()
                ? R.string.review_finish : R.string.review_next), Ui.GREEN, Ui.TINT);
        remembered.setOnClickListener(view -> {
            remembered.setEnabled(false);
            next.setEnabled(false);
            StudyPlan.Attempt attempt = new StudyPlan.Attempt(requestId, WordQuery.from(entry.word),
                    LearningEvent.Source.FAVORITES, LearningEvent.Type.RECALL,
                    revealed ? LearningEvent.Result.REVEALED : LearningEvent.Result.RIGHT,
                    revealed ? 1 : 0, 0, !revealed, null, false);
            StudyPlan.submit(this, null, false, attempt, recorded -> {
                if (isDestroyed()) {
                    return;
                }
                if (recorded != null) {
                    advance();
                } else {
                    remembered.setEnabled(true);
                    next.setEnabled(true);
                    Toast.makeText(this, R.string.study_save_failed, Toast.LENGTH_SHORT).show();
                }
            });
        });
        next.setOnClickListener(view -> advance());
        body.addView(remembered, Ui.row(this, 14));
        body.addView(next, Ui.row(this, 8));
    }

    private void showMessage(int message) {
        body.addView(Ui.text(this, getString(message), 15, Ui.MUTED, false), Ui.row(this, 18));
    }

    private void advance() {
        index++;
        revealed = false;
        requestId = LearningEvent.requestId();
        showCard();
    }

    private void reveal(WordHistory.Entry entry, Button button, TextView answer) {
        revealed = true;
        button.setVisibility(View.GONE);
        answer.setVisibility(View.VISIBLE);
        answer.setText(R.string.lookup_loading);
        Dictionary.lookup(this, WordQuery.from(entry.word), result -> {
            Dictionary.Entry meaning = result.entry;
            if (meaning == null) {
                answer.setText(result.failed ? R.string.lookup_failed : R.string.lookup_not_found);
            } else {
                answer.setText(meaning.translation.isEmpty() ? meaning.definition : meaning.translation);
            }
        });
    }
}
