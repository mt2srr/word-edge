package cn.wordedge.app;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.Insets;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

final class LookupSheet extends Ui.DismissibleFrame {
    private final LinearLayout definitions;
    private final TextView pronunciation;
    private final WordQuery query;
    private final TextView searchCount;
    private final Button saveWord;
    private final TextView books;
    private final TextView source;
    private final TextView learningStatus;
    private final TextView schedule;
    private final LinearLayout aliasAudio;
    private final LinearLayout joinActions;
    private final Button join;
    private final Button skip;
    private final Button retry;
    private final Button practice;
    private final LearningEvent.Source lookupSource;
    private final String requestId;
    private final BroadcastReceiver dateChanges = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refresh();
        }
    };
    private WordHistory.Details details;
    private String joinId;
    private String favoriteId;
    private String declinedDay;
    private String joinedDay;
    private boolean retryJoin;
    private boolean autoPending;
    private boolean lookupDone;
    private boolean reading;
    private boolean saving;
    private boolean saved;

    LookupSheet(Context context, WordQuery query, Runnable close) {
        this(context, query, close, null, false, null);
    }

    LookupSheet(Context context, WordQuery query, Runnable close, LearningEvent.Source lookupSource,
            boolean automatic, Bundle state) {
        super(context, close);
        this.query = query;
        this.lookupSource = lookupSource;
        requestId = state == null ? LearningEvent.requestId() : state.getString("request");
        autoPending = state == null ? automatic : state.getBoolean("auto");
        if (state != null) {
            joinId = state.getString("join");
            favoriteId = state.getString("favorite");
            declinedDay = state.getString("declined");
            joinedDay = state.getString("joined");
            retryJoin = joinId != null;
        }
        setBackgroundColor(0x640a1d16);
        setOnClickListener(view -> close.run());
        setOnApplyWindowInsetsListener((view, insets) -> {
            Insets safe = Ui.safeInsets(insets);
            setPadding(safe.left + Ui.dp(context, 12), safe.top + Ui.dp(context, 12),
                    safe.right + Ui.dp(context, 12), safe.bottom + Ui.dp(context, 10));
            return insets;
        });

        ScrollView scroller = new SheetScrollView(context);
        scroller.setBackground(Ui.shape(context, Ui.PAPER, 26, Color.TRANSPARENT));
        scroller.setElevation(Ui.dp(context, 8));
        scroller.setClipToOutline(true);
        scroller.setVerticalScrollBarEnabled(false);
        scroller.setClickable(true);
        LinearLayout card = Ui.column(context);
        int inset = Ui.dp(context, 20);
        card.setPadding(inset, Ui.dp(context, 12), inset, inset);
        card.setClickable(true);
        scroller.addView(card, new FrameLayout.LayoutParams(-1, -2));
        addView(scroller, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));

        LinearLayout header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout labels = Ui.column(context);
        TextView title = Ui.text(context, context.getString(R.string.lookup_title), 14, Ui.GREEN, true);
        labels.addView(title, Ui.row(context, 0));
        searchCount = Ui.text(context, "", 13, Ui.MUTED, false);
        searchCount.setVisibility(View.GONE);
        labels.addView(searchCount, Ui.row(context, 6));
        header.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(Ui.closeButton(context, close), new LinearLayout.LayoutParams(
                Ui.dp(context, 48), Ui.dp(context, 48)));
        card.addView(header, Ui.row(context, 0));

        TextView word = Ui.text(context, query == null ? "" : query.display, 33, Ui.INK, true);
        card.addView(word, Ui.row(context, 5));
        pronunciation = Ui.text(context, "", 15, Ui.MUTED, false);
        pronunciation.setVisibility(View.GONE);
        card.addView(pronunciation, Ui.row(context, 7));
        books = info(card);
        source = info(card);
        learningStatus = info(card);
        joinActions = new LinearLayout(context);
        join = Ui.button(context, context.getString(R.string.entry_join), Ui.PAPER, Ui.GREEN);
        skip = Ui.button(context, context.getString(R.string.entry_skip), Ui.GREEN, Ui.TINT);
        join.setOnClickListener(view -> joinToday());
        skip.setOnClickListener(view -> {
            declinedDay = details.day();
            renderHistory();
            handoffIfReady();
        });
        joinActions.addView(join, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams skipParams = new LinearLayout.LayoutParams(0, -2, 1);
        skipParams.setMarginStart(Ui.dp(context, 8));
        joinActions.addView(skip, skipParams);
        joinActions.setVisibility(View.GONE);
        card.addView(joinActions, Ui.row(context, 8));
        retry = Ui.button(context, context.getString(R.string.study_reload), Ui.GREEN, Ui.TINT);
        retry.setVisibility(View.GONE);
        retry.setOnClickListener(view -> refresh());
        card.addView(retry, Ui.row(context, 8));
        practice = Ui.button(context, context.getString(R.string.entry_practice), Ui.GREEN, Ui.TINT);
        practice.setVisibility(View.GONE);
        practice.setOnClickListener(view -> {
            Intent intent = SpellingSessionActivity.forWord(context, details.day(), details.kind(), query);
            if (!(context instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            if (!(context instanceof Activity)) close.run();
        });

        saveWord = Ui.button(context, context.getString(R.string.wordbook_add), Ui.GREEN, Ui.TINT);
        aliasAudio = Ui.column(context);
        if (query != null) {
            card.addView(new PronunciationBar(context, query.display, false, null), Ui.row(context, 10));
            card.addView(aliasAudio, Ui.row(context, 8));
            Button doubao = Ui.button(context, context.getString(R.string.doubao_action), Ui.PAPER, Ui.GREEN);
            doubao.setOnClickListener(view -> {
                autoPending = false;
                launchDoubao();
            });
            card.addView(doubao, Ui.row(context, 16));

            LinearLayout actions = new LinearLayout(context);
            saveWord.setEnabled(false);
            saveWord.setOnClickListener(view -> toggleSaved());
            actions.addView(saveWord, new LinearLayout.LayoutParams(0, -2, 1));
            Button edit = Ui.button(context, context.getString(R.string.prompt_edit), Ui.GREEN, Ui.TINT);
            edit.setOnClickListener(view -> {
                PromptActivity.open(context, query);
                if (!(context instanceof Activity)) {
                    close.run();
                }
            });
            LinearLayout.LayoutParams editParams = new LinearLayout.LayoutParams(0, -2, 1);
            editParams.setMarginStart(Ui.dp(context, 8));
            actions.addView(edit, editParams);
            card.addView(actions, Ui.row(context, 8));
        } else {
            word.setVisibility(View.GONE);
        }
        definitions = Ui.column(context);
        card.addView(definitions, Ui.row(context, 16));
        schedule = info(card);
        card.addView(practice, Ui.row(context, 14));

        if (query == null) {
            showMessage(R.string.lookup_invalid);
        } else {
            showMessage(R.string.lookup_loading);
            Dictionary.lookup(context, query, this::showResult);
        }
    }

    private TextView info(LinearLayout card) {
        TextView view = Ui.text(getContext(), "", 13, Ui.MUTED, false);
        view.setVisibility(View.GONE);
        card.addView(view, Ui.row(getContext(), 7));
        return view;
    }

    Bundle saveState() {
        Bundle state = new Bundle();
        state.putString("request", requestId);
        state.putString("join", joinId);
        state.putString("favorite", favoriteId);
        state.putString("declined", declinedDay);
        state.putString("joined", joinedDay);
        state.putBoolean("auto", autoPending);
        return state;
    }

    void initialJoin(WordHistory.Details result) {
        if (result.joined()) joinedDay = result.day();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (query != null) {
            IntentFilter filter = new IntentFilter(Intent.ACTION_DATE_CHANGED);
            filter.addAction(Intent.ACTION_TIME_CHANGED);
            filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
            Context context = getContext();
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(dateChanges, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                context.registerReceiver(dateChanges, filter);
            }
            refresh();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        if (query != null) getContext().unregisterReceiver(dateChanges);
        super.onDetachedFromWindow();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) refresh();
    }

    private void refresh() {
        if (query == null || !isAttachedToWindow() || reading || saving) {
            return;
        }
        reading = true;
        if (lookupSource != null && !lookupDone) {
            WordHistory.lookup(getContext(), query, requestId, lookupSource, this::readHistory);
        } else {
            WordHistory.get(getContext(), query, this::readHistory);
        }
    }

    private void readHistory(WordHistory.Details result) {
        reading = false;
        if (!isAttachedToWindow()) return;
        details = result;
        lookupDone = result != null;
        renderHistory();
        if (result != null && retryJoin) {
            retryJoin = false;
            joinToday();
        } else {
            handoffIfReady();
        }
    }

    private void renderHistory() {
        Context context = getContext();
        searchCount.setVisibility(View.VISIBLE);
        retry.setVisibility(details == null ? View.VISIBLE : View.GONE);
        if (details == null) {
            searchCount.setText(SyncStore.frozen?R.string.sync_write_paused:R.string.wordbook_failed);
            joinActions.setVisibility(View.GONE);
            saveWord.setEnabled(false);
            return;
        }
        WordHistory.Entry entry = details.entry();
        saved = entry.saved;
        searchCount.setText(context.getString(R.string.lookup_count, entry.lookupCount));
        saveWord.setText(saved ? R.string.wordbook_remove : R.string.wordbook_add);
        saveWord.setEnabled(!saving);
        if (details.source() != null) {
            source.setText(context.getString(R.string.entry_source_date,
                    context.getString(details.source().label), details.firstDay()));
            source.setVisibility(View.VISIBLE);
        }
        if (details.phase() != null) {
            schedule.setText(context.getString(R.string.entry_schedule, context.getString(details.phase().label),
                    Memory.timeLabel(details.dueAt())));
            schedule.setVisibility(View.VISIBLE);
        }
        boolean offer = lookupSource == LearningEvent.Source.SCREEN && !details.recorded()
                && !details.day().equals(declinedDay);
        learningStatus.setVisibility(offer || details.recorded() || saving ? View.VISIBLE : View.GONE);
        if (saving) {
            learningStatus.setText(R.string.entry_saving);
        } else if (details.recorded()) {
            learningStatus.setText(lookupSource != LearningEvent.Source.SCREEN && details.day().equals(joinedDay)
                    ? R.string.entry_joined : R.string.entry_recorded);
        } else if (offer) {
            learningStatus.setText(R.string.entry_join_question);
        }
        joinActions.setVisibility(offer && !saving ? View.VISIBLE : View.GONE);
        join.setText(joinId == null ? R.string.entry_join : R.string.study_reload);
        practice.setVisibility(details.recorded() && !saving ? View.VISIBLE : View.GONE);
    }

    private void toggleSaved() {
        if (saving || details == null) return;
        saving = true;
        renderHistory();
        Context context = getContext();
        if (saved) {
            WordHistory.removeSaved(context, query, this::savedFavorite);
        } else {
            if (favoriteId == null) favoriteId = LearningEvent.requestId();
            WordHistory.join(context, query, favoriteId, LearningEvent.Source.FAVORITES, this::savedFavorite);
        }
    }

    private void savedFavorite(WordHistory.Details result) {
        if (result != null) favoriteId = null;
        finishSave(result, R.string.wordbook_save_failed);
    }

    private void joinToday() {
        if (saving || details == null) return;
        if (joinId == null) joinId = requestId + "/join/" + details.day();
        saving = true;
        renderHistory();
        WordHistory.join(getContext(), query, joinId, LearningEvent.Source.SCREEN, result -> {
            if (result != null) joinId = null;
            finishSave(result, R.string.study_save_failed);
        });
    }

    private void finishSave(WordHistory.Details result, int failure) {
        saving = false;
        if (!isAttachedToWindow()) return;
        if (result == null) {
            Toast.makeText(getContext(), SyncStore.frozen?R.string.sync_write_paused:failure, Toast.LENGTH_SHORT).show();
        } else {
            details = result;
            if (result.joined()) joinedDay = result.day();
        }
        renderHistory();
        handoffIfReady();
    }

    private void handoffIfReady() {
        if (autoPending && details != null && !saving
                && (details.recorded() || details.day().equals(declinedDay))) {
            autoPending = false;
            launchDoubao();
        }
    }

    private void launchDoubao() {
        Context context = getContext();
        if (Doubao.ask(context, query) && !(context instanceof Activity)) {
            performClick();
        }
    }

    private void showResult(Dictionary.Result result) {
        definitions.removeAllViews();
        Dictionary.Entry entry = result.entry;
        boolean alias = entry != null && !entry.key.equals(query.key);
        aliasAudio.removeAllViews();
        if (alias) {
            Context context = getContext();
            aliasAudio.addView(Ui.text(context, context.getString(R.string.recording_base_form, entry.word),
                    13, Ui.MUTED, true), Ui.row(context, 0));
            aliasAudio.addView(new PronunciationBar(context, entry.word, false, null), Ui.row(context, 6));
        }
        ExamBook.labels(getContext(), alias ? entry.key : query.key, labels -> {
            if (labels == null) labels = getContext().getString(R.string.entry_books_failed);
            books.setText(alias ? getContext().getString(R.string.entry_match, entry.word, labels) : labels);
            books.setVisibility(View.VISIBLE);
        });
        if (entry == null) {
            showMessage(result.failed ? R.string.lookup_failed : R.string.lookup_not_found);
            return;
        }
        String ipa = entry.phonetic.isEmpty() ? "" : "/" + entry.phonetic + "/";
        if (!ipa.isEmpty()) {
            pronunciation.setText(ipa);
            pronunciation.setVisibility(View.VISIBLE);
        }
        addDefinition(R.string.lookup_chinese, entry.translation);
        addDefinition(R.string.lookup_english, entry.definition);
        Examples.Question example = Examples.find(query.key);
        if (example != null) {
            addDefinition(R.string.entry_example, example.prompt().replace("___", example.answer()));
        }
        addDefinition(R.string.entry_memory_tip, Examples.mnemonic(query.key));
    }

    private void showMessage(int message) {
        Context context = getContext();
        definitions.addView(Ui.text(context, context.getString(message), 15, Ui.MUTED, false),
                Ui.row(context, 0));
    }

    private void addDefinition(int label, String value) {
        if (value.isEmpty()) {
            return;
        }
        Context context = getContext();
        TextView heading = Ui.text(context, context.getString(label), 13, Ui.GREEN, true);
        heading.setAccessibilityHeading(true);
        definitions.addView(heading, Ui.row(context, definitions.getChildCount() == 0 ? 0 : 16));
        TextView text = Ui.text(context, value, 16, Ui.INK, false);
        text.setLineSpacing(Ui.dp(context, 5), 1);
        text.setTextIsSelectable(true);
        definitions.addView(text, Ui.row(context, 8));
    }

    private static final class SheetScrollView extends ScrollView {
        SheetScrollView(Context context) {
            super(context);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int width = Math.min(MeasureSpec.getSize(widthSpec), Ui.dp(getContext(), 520));
            int height = Math.round(MeasureSpec.getSize(heightSpec) * 0.78f);
            super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(height, MeasureSpec.AT_MOST));
        }
    }
}
