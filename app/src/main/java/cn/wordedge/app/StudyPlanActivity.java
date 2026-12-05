package cn.wordedge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.function.IntConsumer;

public final class StudyPlanActivity extends Activity {
    private final ExamBook[] books = ExamBook.values();
    private final Button[] bookButtons = new Button[books.length];
    private final BroadcastReceiver dateChanges = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refresh();
        }
    };

    private TextView bookProgress;
    private TextView due;
    private TextView fresh;
    private TextView progress;
    private TextView status;
    private Button goalButton;
    private Button reviewGoal;
    private Button mix;
    private Button retention;
    private Button more;
    private Button start;
    private final Handler timer = new Handler(Looper.getMainLooper());
    private final Runnable nextCheck = this::refresh;
    private StudyPlan.Day day;
    private Speech speechProbe;
    private int request;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        FrameLayout root = Ui.page(this);
        LinearLayout page = Ui.pageColumn(this, root, R.string.study_title);
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout content = Ui.column(this);
        scroll.addView(content, new FrameLayout.LayoutParams(-1, -2));
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        content.addView(tasksCard(), Ui.row(this, 16));
        Button manual = Ui.button(this, getString(R.string.entry_input), Ui.GREEN, Ui.TINT);
        manual.setOnClickListener(view -> startActivity(new Intent(this, ManualWordActivity.class)));
        content.addView(manual, Ui.row(this, 12));
        Button spelling = Ui.button(this, getString(R.string.spelling_title), Ui.GREEN, Ui.TINT);
        spelling.setOnClickListener(view -> startActivity(new Intent(this, SpellingActivity.class)));
        content.addView(spelling, Ui.row(this, 12));
        content.addView(settingsCard(), Ui.row(this, 14));
        content.addView(Ui.text(this, getString(R.string.study_data_source),
                12, Ui.MUTED, false), Ui.row(this, 16));
    }

    @Override
    protected void onStart() {
        super.onStart();
        IntentFilter filter = new IntentFilter(Intent.ACTION_DATE_CHANGED);
        filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        filter.addAction(Intent.ACTION_TIME_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(dateChanges, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(dateChanges, filter);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        if (RecordingOptions.mode(this) == RecordingOptions.Mode.HUMAN) return;
        boolean hadVoice = Speech.available(this);
        if (speechProbe != null) speechProbe.close();
        speechProbe = new Speech(this, state -> {
            if (hadVoice != (state == Speech.Status.READY)) refresh();
        });
    }

    @Override
    protected void onPause() {
        if (speechProbe != null) {
            speechProbe.close();
            speechProbe = null;
        }
        super.onPause();
    }

    @Override
    protected void onStop() {
        unregisterReceiver(dateChanges);
        timer.removeCallbacks(nextCheck);
        request++;
        super.onStop();
    }

    private LinearLayout tasksCard() {
        LinearLayout card = card(Ui.DARK, Color.TRANSPARENT);
        card.addView(Ui.text(this, getString(R.string.study_today),
                23, Ui.PAPER, true), Ui.row(this, 0));

        LinearLayout counts = new LinearLayout(this);
        due = Ui.text(this, "—", 34, Ui.PAPER, true);
        fresh = Ui.text(this, "—", 34, Ui.PAPER, true);
        counts.addView(stat(due, R.string.study_due), new LinearLayout.LayoutParams(0, -2, 1));
        counts.addView(stat(fresh, R.string.study_new), new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(counts, Ui.row(this, 16));

        progress = Ui.text(this, "", 14, Ui.DARK_TEXT, false);
        card.addView(progress, Ui.row(this, 14));
        status = Ui.text(this, "", 14, Ui.DARK_TEXT, false);
        card.addView(status, Ui.row(this, 8));
        start = Ui.button(this, getString(R.string.study_start), Ui.DARK, Ui.LIME);
        start.setOnClickListener(view -> {
            if (day == null) {
                refresh();
            } else if (!day.queue().isEmpty()) {
                start.setEnabled(false);
                startActivity(new Intent(this, StudySessionActivity.class));
            }
        });
        card.addView(start, Ui.row(this, 16));
        more = Ui.button(this, getString(R.string.study_more), Ui.DARK, Ui.LIME);
        more.setOnClickListener(view -> startActivity(new Intent(this, StudySessionActivity.class)
                .putExtra(StudyPlan.MORE, true)));
        more.setVisibility(View.GONE);
        card.addView(more, Ui.row(this, 8));
        return card;
    }

    private LinearLayout stat(TextView number, int label) {
        LinearLayout item = Ui.column(this);
        item.addView(number, Ui.row(this, 0));
        item.addView(Ui.text(this, getString(label), 14, Ui.DARK_TEXT, false), Ui.row(this, 4));
        return item;
    }

    private LinearLayout settingsCard() {
        LinearLayout card = card(Ui.PAPER, Ui.BORDER);
        card.addView(Ui.text(this, getString(R.string.study_books),
                18, Ui.INK, true), Ui.row(this, 0));
        LinearLayout choices = new LinearLayout(this);
        for (int index = 0; index < books.length; index++) {
            ExamBook book = books[index];
            Button option = Ui.button(this, getString(book.label), Ui.GREEN, Ui.TINT);
            option.setPadding(Ui.dp(this, 6), Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10));
            option.setOnClickListener(view -> {
                Preferences.setShared(this,Preferences.STUDY_BOOK,book.id,ok->refresh());
            });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
            if (index > 0) {
                params.setMarginStart(Ui.dp(this, 6));
            }
            choices.addView(option, params);
            bookButtons[index] = option;
        }
        card.addView(choices, Ui.row(this, 12));
        bookProgress = Ui.text(this, "", 14, Ui.MUTED, false);
        card.addView(bookProgress, Ui.row(this, 10));
        goalButton = Ui.button(this, "", Ui.GREEN, Ui.TINT);
        goalButton.setOnClickListener(view -> editNumber(R.string.study_change_goal, R.string.study_goal_hint,
                StudyPlan.goal(this), 0, Integer.MAX_VALUE,
                value -> saveSetting(Preferences.STUDY_NEW_GOAL, value)));
        card.addView(goalButton, Ui.row(this, 14));
        reviewGoal = Ui.button(this, "", Ui.GREEN, Ui.TINT);
        reviewGoal.setOnClickListener(view -> editNumber(R.string.study_change_review_goal,
                R.string.study_review_goal_hint, StudyPlan.reviewGoal(this), 0, Integer.MAX_VALUE,
                value -> saveSetting(Preferences.STUDY_REVIEW_GOAL, value)));
        card.addView(reviewGoal, Ui.row(this, 8));
        mix = Ui.button(this, "", Ui.GREEN, Ui.TINT);
        mix.setOnClickListener(view -> chooseMix());
        card.addView(mix, Ui.row(this, 8));
        retention = Ui.button(this, "", Ui.GREEN, Ui.TINT);
        retention.setOnClickListener(view -> editNumber(R.string.study_change_retention,
                R.string.study_retention_hint, StudyPlan.retention(this), 70, 99,
                value -> saveSetting(Preferences.STUDY_RETENTION, value)));
        card.addView(retention, Ui.row(this, 8));
        return card;
    }

    private LinearLayout card(int fill, int border) {
        LinearLayout card = Ui.column(this);
        int padding = Ui.dp(this, 18);
        card.setPadding(padding, padding, padding, padding);
        card.setBackground(Ui.shape(this, fill, 23, border));
        return card;
    }

    private void refresh() {
        timer.removeCallbacks(nextCheck);
        int current = ++request;
        ExamBook selected = ExamBook.selected(this);
        int goal = StudyPlan.goal(this);
        for (int index = 0; index < books.length; index++) {
            boolean active = books[index] == selected;
            bookButtons[index].setSelected(active);
            Ui.buttonColors(bookButtons[index], active ? Ui.PAPER : Ui.GREEN,
                    active ? Ui.GREEN : Ui.TINT);
        }
        goalButton.setText(getString(R.string.study_goal, goal));
        reviewGoal.setText(getString(R.string.study_review_goal, StudyPlan.reviewGoal(this)));
        mix.setText(getString(R.string.study_mix, getString(mixLabel(StudyPlan.mix(this)))));
        retention.setText(getString(R.string.study_retention, StudyPlan.retention(this)));
        day = null;
        due.setText("—");
        fresh.setText("—");
        progress.setVisibility(View.GONE);
        bookProgress.setVisibility(View.GONE);
        status.setVisibility(View.VISIBLE);
        status.setText(R.string.study_loading);
        start.setVisibility(View.GONE);
        more.setVisibility(View.GONE);

        StudyPlan.load(this, selected, goal, result -> {
            if (current != request || isFinishing()) {
                return;
            }
            if (result == null) {
                status.setText(R.string.study_load_failed);
                start.setText(R.string.study_reload);
                start.setEnabled(true);
                start.setVisibility(View.VISIBLE);
                return;
            }
            day = result;
            due.setText(getString(R.string.study_number, day.dueCount()));
            fresh.setText(getString(R.string.study_number, day.newCount()));
            bookProgress.setText(getString(R.string.study_book_progress, day.bookLearned(), day.bookSize()));
            bookProgress.setVisibility(View.VISIBLE);
            progress.setText(getString(R.string.study_today_progress, day.learnedToday(), goal));
            progress.setVisibility(View.VISIBLE);
            if (day.overLimit() > 0) {
                more.setText(getString(R.string.study_more_count, day.overLimit()));
                more.setVisibility(View.VISIBLE);
            }
            if (day.nextShortAt() > 0) {
                long wait = Math.max(250, day.nextShortAt() - System.currentTimeMillis());
                timer.postDelayed(nextCheck, wait);
            }
            if (day.queue().isEmpty()) {
                if (day.nextShortAt() > 0) {
                    status.setText(getString(R.string.study_next_ready, Memory.timeLabel(day.nextShortAt())));
                } else if (day.overLimit() > 0) {
                    status.setText(R.string.study_review_limit);
                } else {
                    status.setText(day.bookLearned() == day.bookSize()
                            ? R.string.study_exhausted : R.string.study_complete);
                }
            } else {
                status.setVisibility(View.GONE);
                start.setText(R.string.study_start);
                start.setEnabled(true);
                start.setVisibility(View.VISIBLE);
            }
        });
    }

    private void chooseMix() {
        String[] labels = {getString(R.string.study_mix_two), getString(R.string.study_mix_three),
                getString(R.string.study_mix_only)};
        int selected = StudyPlan.mix(this) == 0 ? 2 : StudyPlan.mix(this) - 2;
        new AlertDialog.Builder(this).setTitle(R.string.study_mix_title)
                .setSingleChoiceItems(labels, selected, (dialog, index) -> {
                    saveSetting(Preferences.STUDY_MIX, index == 2 ? 0 : index + 2);
                    dialog.dismiss();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private static int mixLabel(int ratio) {
        return ratio == 0 ? R.string.study_mix_only
                : ratio == 3 ? R.string.study_mix_three : R.string.study_mix_two;
    }

    private void saveSetting(String key, int value) {
        Preferences.setShared(this,key,value,ok->refresh());
    }

    private void editNumber(int title, int help, int initial, int minimum, int maximum, IntConsumer save) {
        EditText field = new EditText(this);
        field.setInputType(InputType.TYPE_CLASS_NUMBER);
        field.setSingleLine(true);
        field.setText(getString(R.string.study_number, initial));
        field.setSelectAllOnFocus(true);
        LinearLayout wrapper = Ui.column(this);
        int padding = Ui.dp(this, 24);
        wrapper.setPadding(padding, 0, padding, 0);
        wrapper.addView(field, Ui.row(this, 0));

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(help)
                .setView(wrapper)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.study_goal_save, null)
                .create();
        dialog.show();
        field.requestFocus();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            int value;
            try {
                value = Integer.parseInt(field.getText().toString().trim());
                if (value < minimum || value > maximum) {
                    field.setError(getString(R.string.study_number_invalid));
                    return;
                }
            } catch (NumberFormatException error) {
                field.setError(getString(R.string.study_number_invalid));
                return;
            }
            dialog.dismiss();
            save.accept(value);
        });
    }
}
