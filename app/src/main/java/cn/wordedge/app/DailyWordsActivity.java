package cn.wordedge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

public final class DailyWordsActivity extends Activity {
    private static final int[] FILTER_LABELS = {R.string.entry_all, R.string.spelling_new,
            R.string.spelling_review, R.string.entry_legacy};

    private FrameLayout root;
    private LookupSheet detail;
    private TextView totals;
    private TextView status;
    private Button filter;
    private ArrayAdapter<String> adapter;
    private List<SpellingHistory.Card> words = List.of();
    private String date;
    private int kind = SpellingHistory.ALL;
    private int request;

    static Intent intent(Context context, String date) {
        return new Intent(context, DailyWordsActivity.class).putExtra("date", date);
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        date = getIntent().getStringExtra("date");
        if (date == null) {
            finish();
            return;
        }
        if (state != null) kind = state.getInt("kind", SpellingHistory.ALL);
        root = Ui.page(this);
        LinearLayout content = Ui.pageColumn(this, root, R.string.wordbook_daily);
        content.addView(Ui.text(this, date, 22, Ui.INK, true), Ui.row(this, 14));
        totals = Ui.text(this, "", 14, Ui.MUTED, false);
        totals.setLineSpacing(Ui.dp(this, 4), 1);
        content.addView(totals, Ui.row(this, 8));

        filter = Ui.button(this, getString(FILTER_LABELS[kind + 1]), Ui.GREEN, Ui.TINT);
        String[] labels = new String[FILTER_LABELS.length];
        for (int index = 0; index < labels.length; index++) labels[index] = getString(FILTER_LABELS[index]);
        filter.setOnClickListener(view -> new AlertDialog.Builder(this)
                .setTitle(R.string.entry_filter)
                .setSingleChoiceItems(labels, kind + 1, (dialog, index) -> {
                    kind = index - 1;
                    filter.setText(FILTER_LABELS[index]);
                    dialog.dismiss();
                    loadWords();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show());
        content.addView(filter, Ui.row(this, 12));
        Button performance = Ui.button(this, getString(R.string.practice_stats), Ui.GREEN, Ui.TINT);
        performance.setOnClickListener(view -> showPerformance());
        content.addView(performance, Ui.row(this, 8));

        status = Ui.text(this, "", 14, Ui.MUTED, false);
        content.addView(status, Ui.row(this, 8));
        ListView list = new ListView(this);
        adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1);
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, row, position, id) -> show(words.get(position).word));
        content.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (date == null) return;
        WordHistory.listDays(this, days -> {
            if (days == null || isFinishing() || isDestroyed()) return;
            for (WordHistory.Day day : days) {
                if (date.equals(day.date())) {
                    totals.setText(getString(R.string.study_day_summary,
                            getString(R.string.study_day_groups, day.learned(), day.reviewed(), day.legacy()),
                            getString(R.string.study_day_attempts, day.attempts(), day.tasks()),
                            getString(R.string.study_day_spelling, day.spellingRate(), day.correct(),
                                    day.incorrect(), day.hinted(), day.revealed())));
                    break;
                }
            }
        });
        loadWords();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("kind", kind);
    }

    private void loadWords() {
        int current = ++request;
        SpellingHistory.listWords(this, date, kind, result -> {
            if (current != request || isFinishing() || isDestroyed()) return;
            words = result == null ? List.of() : result;
            List<String> labels = new ArrayList<>(words.size());
            for (SpellingHistory.Card word : words) {
                labels.add(word.word.display + "  ·  " + getString(SpellingHistory.kindLabel(word.kind)));
            }
            adapter.clear();
            adapter.addAll(labels);
            status.setText(result == null ? getString(R.string.wordbook_failed)
                    : words.isEmpty() ? getString(R.string.spelling_empty_group) : "");
        });
    }

    private void show(WordQuery word) {
        if (detail != null) return;
        detail = new LookupSheet(this, word, () -> {
            root.removeView(detail);
            detail = null;
        });
        root.addView(detail, new FrameLayout.LayoutParams(-1, -1));
        detail.requestFocus();
    }

    private void showPerformance() {
        WordHistory.practiceStats(this, date, stats -> {
            if (isFinishing() || isDestroyed()) return;
            List<String> lines = new ArrayList<>();
            if (stats != null) {
                for (WordHistory.PracticeStats item : stats) {
                    lines.add(getString(R.string.practice_stats_type, getString(item.type().label),
                            item.correct(), item.incorrect(), item.hinted(), item.revealed(), item.difficult()));
                }
            }
            new AlertDialog.Builder(this).setTitle(R.string.practice_stats)
                    .setMessage(stats == null ? getString(R.string.wordbook_failed)
                            : lines.isEmpty() ? getString(R.string.practice_stats_empty) : String.join("\n\n", lines))
                    .setPositiveButton(android.R.string.ok, null).show();
        });
    }
}
