package cn.wordedge.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

public final class WordBookActivity extends Activity {
    private static final int SAVED = 0;
    private static final int HISTORY = 1;
    private static final int DAILY = 2;
    private static final String TAB = "tab";
    private static final int[] TAB_LABELS = {
            R.string.wordbook_saved, R.string.wordbook_history, R.string.wordbook_daily};
    private static final int[] EMPTY_LABELS = {
            R.string.wordbook_empty_saved, R.string.wordbook_empty_history, R.string.wordbook_empty_daily};

    private final Runnable changed = this::refresh;
    private final BookAdapter adapter = new BookAdapter();
    private final Button[] tabs = new Button[TAB_LABELS.length];
    private int selectedTab;
    private int request;
    private FrameLayout root;
    private TextView empty;
    private ListView list;
    private Button review;
    private LookupSheet detail;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        selectedTab = state == null ? SAVED : state.getInt(TAB, SAVED);
        root = Ui.page(this);
        LinearLayout content = Ui.pageColumn(this, root, R.string.wordbook_title);

        LinearLayout choices = new LinearLayout(this);
        for (int index = 0; index < tabs.length; index++) {
            int tab = index;
            Button button = Ui.button(this, getString(TAB_LABELS[tab]), Ui.GREEN, Ui.TINT);
            button.setTextSize(14);
            button.setPadding(Ui.dp(this, 5), Ui.dp(this, 10), Ui.dp(this, 5), Ui.dp(this, 10));
            button.setOnClickListener(view -> select(tab));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
            if (tab > 0) {
                params.setMarginStart(Ui.dp(this, 6));
            }
            choices.addView(button, params);
            tabs[tab] = button;
        }
        content.addView(choices, Ui.row(this, 16));

        FrameLayout results = new FrameLayout(this);
        results.setBackground(Ui.shape(this, Ui.PAPER, 20, Ui.BORDER));
        results.setClipToOutline(true);
        list = new ListView(this);
        list.setDivider(new ColorDrawable(Ui.BORDER));
        list.setDividerHeight(Ui.dp(this, 1));
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, row, position, id) -> open(adapter.getItem(position)));
        results.addView(list, new FrameLayout.LayoutParams(-1, -1));
        empty = Ui.text(this, getString(R.string.wordbook_loading), 15, Ui.MUTED, false);
        empty.setGravity(Gravity.CENTER);
        int inset = Ui.dp(this, 20);
        empty.setPadding(inset, inset, inset, inset);
        results.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        list.setEmptyView(empty);
        LinearLayout.LayoutParams resultsParams = new LinearLayout.LayoutParams(-1, 0, 1);
        resultsParams.topMargin = Ui.dp(this, 12);
        content.addView(results, resultsParams);

        review = Ui.button(this, getString(R.string.review_start), Ui.PAPER, Ui.GREEN);
        review.setOnClickListener(view -> startActivity(new Intent(this, ReviewActivity.class)));
        review.setVisibility(View.GONE);
        content.addView(review, Ui.row(this, 12));
        updateTabs();
    }

    @Override
    protected void onStart() {
        super.onStart();
        WordHistory.addListener(changed);
        refresh();
    }

    @Override
    protected void onStop() {
        WordHistory.removeListener(changed);
        request++;
        super.onStop();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(TAB, selectedTab);
    }

    private void select(int tab) {
        if (tab == selectedTab) {
            return;
        }
        selectedTab = tab;
        adapter.replace(List.of());
        empty.setText(R.string.wordbook_loading);
        review.setVisibility(View.GONE);
        updateTabs();
        refresh();
    }

    private void updateTabs() {
        for (int index = 0; index < tabs.length; index++) {
            boolean active = index == selectedTab;
            tabs[index].setSelected(active);
            Ui.buttonColors(tabs[index], active ? Ui.PAPER : Ui.GREEN, active ? Ui.GREEN : Ui.TINT);
        }
    }

    private void refresh() {
        int current = ++request;
        if (selectedTab == DAILY) {
            WordHistory.listDays(this, days -> {
                if (current != request) {
                    return;
                }
                List<Row> rows = new ArrayList<>();
                if (days != null) {
                    for (WordHistory.Day day : days) {
                        rows.add(new Row(day.date(), getString(R.string.study_day_count, day.wordCount()),
                                null, day.date()));
                    }
                }
                show(rows, days == null);
            });
            return;
        }
        WordHistory.list(this, selectedTab != HISTORY, entries -> {
            if (current != request) {
                return;
            }
            List<Row> rows = new ArrayList<>();
            if (entries != null) {
                for (WordHistory.Entry entry : entries) {
                    rows.add(new Row(entry.word, getString(R.string.lookup_count, entry.lookupCount),
                            WordQuery.from(entry.word), null));
                }
            }
            show(rows, entries == null);
        });
    }

    private void show(List<Row> rows, boolean failed) {
        adapter.replace(rows);
        empty.setText(failed ? R.string.wordbook_failed : EMPTY_LABELS[selectedTab]);
        review.setVisibility(selectedTab == SAVED && !rows.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void open(Row row) {
        if (row.date != null) {
            startActivity(DailyWordsActivity.intent(this, row.date));
        } else if (row.query != null && detail == null) {
            detail = new LookupSheet(this, row.query, this::closeDetail);
            root.addView(detail, new FrameLayout.LayoutParams(-1, -1));
            detail.requestFocus();
        }
    }

    private void closeDetail() {
        root.removeView(detail);
        detail = null;
    }

    private static final class Row {
        final String title;
        final String count;
        final WordQuery query;
        final String date;

        Row(String title, String count, WordQuery query, String date) {
            this.title = title;
            this.count = count;
            this.query = query;
            this.date = date;
        }
    }

    private static final class BookAdapter extends BaseAdapter {
        private List<Row> rows = List.of();

        void replace(List<Row> rows) {
            this.rows = rows;
            notifyDataSetChanged();
        }

        @Override public int getCount() { return rows.size(); }
        @Override public Row getItem(int position) { return rows.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public boolean areAllItemsEnabled() { return false; }
        @Override public boolean isEnabled(int position) {
            Row row = getItem(position);
            return row.query != null || row.date != null;
        }

        @Override
        public View getView(int position, View recycled, ViewGroup parent) {
            BookRow row = recycled instanceof BookRow ? (BookRow) recycled : new BookRow(parent.getContext());
            Row item = getItem(position);
            row.title.setText(item.title);
            row.count.setText(item.count);
            return row;
        }
    }

    private static final class BookRow extends LinearLayout {
        final TextView title;
        final TextView count;

        BookRow(Context context) {
            super(context);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(Ui.dp(context, 60));
            setPadding(Ui.dp(context, 16), Ui.dp(context, 12), Ui.dp(context, 16), Ui.dp(context, 12));
            title = Ui.text(context, "", 18, Ui.INK, true);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            addView(title, new LinearLayout.LayoutParams(0, -2, 1));
            count = Ui.text(context, "", 13, Ui.GREEN, false);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
            params.setMarginStart(Ui.dp(context, 8));
            addView(count, params);
        }
    }
}
