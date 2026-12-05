package cn.wordedge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

public final class SpellingActivity extends Activity {
    private static final String DATE = "date";
    private static final String KIND = "kind";
    private static final LearningEvent.Type[] MODES = {LearningEvent.Type.SPELL, LearningEvent.Type.LISTEN_MEANING,
            LearningEvent.Type.LISTEN_SPELL, LearningEvent.Type.CLOZE};
    private static final int[] FILTERS = {SpellingHistory.ALL, SpellingHistory.NEW, SpellingHistory.REVIEW,
            SpellingHistory.LEGACY};
    private static final int[] FILTER_LABELS = {
            R.string.spelling_all_count, R.string.spelling_new_count, R.string.spelling_review_count,
            R.string.spelling_legacy_filter};

    private final Button[] groups = new Button[FILTERS.length];
    private List<SpellingHistory.Day> days;
    private SpellingHistory.Day selected;
    private String requestedDate;
    private int kind;
    private int mode;
    private int request;
    private LinearLayout options;
    private Button dateButton;
    private Button modeButton;
    private Button start;
    private TextView status;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        requestedDate = state == null ? null : state.getString(DATE);
        kind = state == null ? SpellingHistory.ALL : state.getInt(KIND, SpellingHistory.ALL);
        mode = state == null ? 0 : state.getInt("mode");

        FrameLayout root = Ui.page(this);
        LinearLayout page = Ui.pageColumn(this, root, R.string.spelling_title);
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = Ui.column(this);
        scroll.addView(content, new FrameLayout.LayoutParams(-1, -2));
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        options = Ui.column(this);
        int padding = Ui.dp(this, 18);
        options.setPadding(padding, padding, padding, padding);
        options.setBackground(Ui.shape(this, Ui.PAPER, 23, Ui.BORDER));
        dateButton = Ui.button(this, getString(R.string.spelling_pick_day), Ui.GREEN, Ui.TINT);
        dateButton.setOnClickListener(view -> chooseDay());
        options.addView(dateButton, Ui.row(this, 0));
        addFilters();
        modeButton = Ui.button(this, "", Ui.GREEN, Ui.TINT);
        modeButton.setOnClickListener(view -> chooseMode());
        options.addView(modeButton, Ui.row(this, 10));
        content.addView(options, Ui.row(this, 16));

        status = Ui.text(this, "", 15, Ui.MUTED, false);
        content.addView(status, Ui.row(this, 14));
        start = Ui.button(this, getString(R.string.spelling_start), Ui.PAPER, Ui.GREEN);
        start.setOnClickListener(view -> {
            if (days == null) {
                loadDays();
            } else if (selected != null && selected.count(kind) > 0) {
                start.setEnabled(false);
                startActivity(SpellingSessionActivity.intent(this, selected.date, kind, MODES[mode]));
            }
        });
        content.addView(start, Ui.row(this, 14));
    }

    @Override
    protected void onResume() {
        super.onResume();
        loadDays();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(DATE, requestedDate);
        outState.putInt(KIND, kind);
        outState.putInt("mode", mode);
    }

    private void addFilters() {
        LinearLayout row = new LinearLayout(this);
        for (int index = 0; index < FILTERS.length; index++) {
            int filter = FILTERS[index];
            Button button = Ui.button(this, "", Ui.GREEN, Ui.TINT);
            button.setTextSize(14);
            button.setPadding(Ui.dp(this, 5), Ui.dp(this, 10), Ui.dp(this, 5), Ui.dp(this, 10));
            button.setOnClickListener(view -> {
                kind = filter;
                renderSelection();
            });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
            if (index > 0) {
                params.setMarginStart(Ui.dp(this, 6));
            }
            if (filter == SpellingHistory.LEGACY) {
                options.addView(row, Ui.row(this, 12));
                options.addView(button, Ui.row(this, 8));
            } else {
                row.addView(button, params);
            }
            groups[index] = button;
        }
    }

    private void loadDays() {
        int current = ++request;
        options.setVisibility(View.GONE);
        start.setVisibility(View.GONE);
        status.setVisibility(View.VISIBLE);
        status.setText(R.string.wordbook_loading);

        SpellingHistory.listDays(this, records -> {
            if (current != request || isFinishing() || isDestroyed()) {
                return;
            }
            days = records;
            selected = null;
            if (days == null) {
                status.setText(R.string.wordbook_failed);
                start.setText(R.string.study_reload);
                start.setEnabled(true);
                start.setAlpha(1);
                start.setVisibility(View.VISIBLE);
                return;
            }
            if (days.isEmpty()) {
                status.setText(R.string.spelling_empty);
                return;
            }
            selected = days.get(0);
            for (SpellingHistory.Day day : days) {
                if (day.date.equals(requestedDate)) {
                    selected = day;
                    break;
                }
            }
            renderSelection();
        });
    }

    private void chooseDay() {
        List<SpellingHistory.Day> choices = days;
        String[] labels = new String[choices.size()];
        for (int index = 0; index < choices.size(); index++) {
            labels[index] = choices.get(index).date;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.spelling_pick_day)
                .setSingleChoiceItems(labels, choices.indexOf(selected), (dialog, index) -> {
                    selected = choices.get(index);
                    renderSelection();
                    dialog.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void renderSelection() {
        requestedDate = selected.date;
        dateButton.setText(getString(R.string.spelling_day, selected.date));
        for (int index = 0; index < FILTERS.length; index++) {
            int filter = FILTERS[index];
            boolean active = filter == kind;
            groups[index].setText(getString(FILTER_LABELS[index], selected.count(filter)));
            groups[index].setSelected(active);
            Ui.buttonColors(groups[index], active ? Ui.PAPER : Ui.GREEN, active ? Ui.GREEN : Ui.TINT);
        }
        options.setVisibility(View.VISIBLE);
        int count = selected.count(kind);
        if (count == 0) {
            status.setText(R.string.spelling_empty_group);
            status.setVisibility(View.VISIBLE);
        } else if (kind == SpellingHistory.ALL && selected.legacy > 0) {
            status.setText(getString(R.string.spelling_legacy_count, selected.legacy));
            status.setVisibility(View.VISIBLE);
        } else {
            status.setVisibility(View.GONE);
        }
        modeButton.setText(getString(R.string.practice_mode, getString(MODES[mode].label)));
        start.setText(mode == 0 ? R.string.spelling_start : R.string.study_task_ready);
        start.setEnabled(count > 0);
        start.setAlpha(count > 0 ? 1 : 0.5f);
        start.setVisibility(View.VISIBLE);
    }

    private void chooseMode() {
        String[] labels = new String[MODES.length];
        for (int index = 0; index < labels.length; index++) labels[index] = getString(MODES[index].label);
        new AlertDialog.Builder(this).setTitle(R.string.practice_mode_title)
                .setSingleChoiceItems(labels, mode, (dialog, index) -> {
                    mode = index;
                    renderSelection();
                    dialog.dismiss();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }
}
