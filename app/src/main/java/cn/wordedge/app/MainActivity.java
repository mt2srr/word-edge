package cn.wordedge.app;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Insets;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsetsController;
import android.view.accessibility.AccessibilityManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

public final class MainActivity extends Activity {
    private FrameLayout root;
    private TextView status;
    private TextView serviceHint;
    private Button settings;
    private Switch edgeSwitch;
    private Switch doubaoSwitch;
    private TextView doubaoHint;
    private SharedPreferences preferences;
    private LookupSheet practiceSheet;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        preferences = Preferences.get(this);
        getWindow().setDecorFitsSystemWindows(false);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Ui.BACKGROUND);

        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BACKGROUND);
        ScrollView scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            Insets safe = Ui.safeInsets(insets);
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });

        int width = Math.min(getResources().getDisplayMetrics().widthPixels, Ui.dp(this, 560));
        LinearLayout content = Ui.column(this);
        content.setPadding(Ui.dp(this, 22), Ui.dp(this, 22), Ui.dp(this, 22), Ui.dp(this, 24));
        content.addView(header(), Ui.row(this, 0));
        Button manual = Ui.button(this, getString(R.string.entry_input), Ui.PAPER, Ui.GREEN);
        manual.setOnClickListener(view -> startActivity(new Intent(this, ManualWordActivity.class)));
        content.addView(manual, Ui.row(this, 16));
        Button sync=Ui.button(this,"设备同步",Ui.GREEN,Ui.TINT);
        sync.setOnClickListener(view->startActivity(new Intent(this,SyncActivity.class)));
        content.addView(sync,Ui.row(this,10));
        content.addView(serviceCard(), Ui.row(this, 16));
        content.addView(preferencesCard(), Ui.row(this, 14));
        content.addView(practiceCard(), Ui.row(this, 14));
        content.addView(privacyNote(), Ui.row(this, 22));
        scroll.addView(content, new FrameLayout.LayoutParams(width, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        root.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        setLightSystemBars(true);
        WordHistory.execute(this,db->true,ready->{if(!isFinishing())onResumeSettings();});
    }

    @Override
    protected void onResume() {
        super.onResume();
        onResumeSettings();
    }

    private void onResumeSettings() {
        boolean enabled = serviceEnabled();
        status.setText(enabled ? R.string.service_on : R.string.service_off);
        status.setTextColor(enabled ? Ui.DARK : Ui.DARK_TEXT);
        status.setBackground(Ui.shape(this, enabled ? Ui.LIME : 0xff315447, 16, Color.TRANSPARENT));
        settings.setText(enabled ? R.string.service_settings : R.string.service_setup);
        serviceHint.setText(enabled ? R.string.service_hint_on : R.string.service_hint_off);
        edgeSwitch.setChecked(preferences.getBoolean(Preferences.SHOW_EDGE, true));
        edgeSwitch.setEnabled(enabled);

        boolean hasDoubao = Doubao.isInstalled(this);
        doubaoSwitch.setChecked(preferences.getBoolean(Preferences.OPEN_DOUBAO, false));
        doubaoSwitch.setEnabled(hasDoubao);
        doubaoHint.setText(hasDoubao ? R.string.doubao_auto_hint : R.string.doubao_missing);
    }

    private LinearLayout header() {
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView mark = new ImageView(this);
        mark.setImageResource(R.drawable.app_icon);
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        header.addView(mark, new LinearLayout.LayoutParams(Ui.dp(this, 39), Ui.dp(this, 39)));
        TextView name = Ui.text(this, getString(R.string.app_name), 23, Ui.INK, true);
        LinearLayout.LayoutParams nameParams = new LinearLayout.LayoutParams(0, -2, 1);
        nameParams.setMarginStart(Ui.dp(this, 11));
        header.addView(name, nameParams);
        Button wordBook = Ui.button(this, getString(R.string.wordbook_title), Ui.GREEN, Ui.TINT);
        wordBook.setOnClickListener(view -> startActivity(new Intent(this, WordBookActivity.class)));
        header.addView(wordBook, new LinearLayout.LayoutParams(-2, -2));
        Button study = Ui.button(this, getString(R.string.study_title), Ui.PAPER, Ui.GREEN);
        study.setOnClickListener(view -> startActivity(new Intent(this, StudyPlanActivity.class)));
        LinearLayout.LayoutParams studyParams = new LinearLayout.LayoutParams(-2, -2);
        studyParams.setMarginStart(Ui.dp(this, 8));
        header.addView(study, studyParams);
        return header;
    }

    private LinearLayout serviceCard() {
        LinearLayout card = card(Ui.DARK, Color.TRANSPARENT);
        LinearLayout heading = new LinearLayout(this);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = Ui.text(this, getString(R.string.service_title), 27, Ui.PAPER, true);
        heading.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        status = Ui.text(this, "", 12, Ui.DARK_TEXT, true);
        status.setPadding(Ui.dp(this, 11), Ui.dp(this, 7), Ui.dp(this, 11), Ui.dp(this, 7));
        heading.addView(status);
        card.addView(heading, Ui.row(this, 0));
        serviceHint = Ui.text(this, "", 15, Ui.DARK_TEXT, false);
        card.addView(serviceHint, Ui.row(this, 12));
        settings = Ui.button(this, getString(R.string.service_setup), Ui.DARK, Ui.LIME);
        settings.setOnClickListener(view -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        card.addView(settings, Ui.row(this, 17));
        return card;
    }

    private LinearLayout preferencesCard() {
        LinearLayout card = card(Ui.PAPER, Ui.BORDER);
        edgeSwitch = toggle(R.string.show_edge, Preferences.SHOW_EDGE);
        card.addView(edgeSwitch, Ui.row(this, 0));
        card.addView(Ui.text(this, getString(R.string.drag_hint), 13, Ui.MUTED, false), Ui.row(this, 1));

        View divider = new View(this);
        divider.setBackgroundColor(Ui.BORDER);
        LinearLayout.LayoutParams dividerParams = new LinearLayout.LayoutParams(-1, Ui.dp(this, 1));
        dividerParams.topMargin = Ui.dp(this, 14);
        card.addView(divider, dividerParams);

        doubaoSwitch = toggle(R.string.doubao_auto, Preferences.OPEN_DOUBAO);
        card.addView(doubaoSwitch, Ui.row(this, 9));
        doubaoHint = Ui.text(this, "", 13, Ui.MUTED, false);
        card.addView(doubaoHint, Ui.row(this, 1));
        Button prompt = Ui.button(this, getString(R.string.prompt_template), Ui.GREEN, Ui.TINT);
        prompt.setOnClickListener(view -> PromptActivity.open(this, null));
        card.addView(prompt, Ui.row(this, 12));
        Button speech = Ui.button(this, getString(R.string.speech_settings), Ui.GREEN, Ui.TINT);
        speech.setOnClickListener(view -> startActivity(new Intent(this, SpeechSettingsActivity.class)));
        card.addView(speech, Ui.row(this, 8));
        return card;
    }

    private Switch toggle(int label, String key) {
        Switch toggle = new Switch(this);
        toggle.setShowText(false);
        toggle.setGravity(Gravity.CENTER_VERTICAL);
        toggle.setText(label);
        toggle.setTextSize(16);
        toggle.setTextColor(Ui.INK);
        toggle.setMinHeight(Ui.dp(this, 44));
        toggle.setThumbTintList(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}}, new int[]{Ui.GREEN, 0xffa4aea6}));
        toggle.setTrackTintList(new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}}, new int[]{0xffa8ceb9, 0xffd8ded7}));
        toggle.setOnCheckedChangeListener((button, checked) -> {
            if(preferences.getBoolean(key,false)==checked)return;
            if(SyncStore.SHARED.contains(key))Preferences.setShared(this,key,checked,ok->{if(!ok)onResumeSettings();});
            else preferences.edit().putBoolean(key,checked).apply();
        });
        return toggle;
    }

    private LinearLayout practiceCard() {
        LinearLayout card = card(Ui.PAPER, Ui.BORDER);
        card.addView(Ui.text(this, getString(R.string.practice_title), 18, Ui.INK, true), Ui.row(this, 0));
        card.addView(Ui.text(this, getString(R.string.practice_hint), 13, Ui.MUTED, false), Ui.row(this, 6));
        card.addView(Ui.text(this, getString(R.string.practice_before), 21, Ui.INK, false), Ui.row(this, 14));
        Button sample = Ui.button(this, getString(R.string.practice_word), Ui.GREEN, Ui.TINT);
        sample.setTextSize(21);
        sample.setOnClickListener(view -> openPractice());
        LinearLayout.LayoutParams sampleParams = new LinearLayout.LayoutParams(-2, -2);
        sampleParams.topMargin = Ui.dp(this, 7);
        card.addView(sample, sampleParams);
        return card;
    }

    private LinearLayout privacyNote() {
        LinearLayout note = Ui.column(this);
        note.setPadding(Ui.dp(this, 2), 0, Ui.dp(this, 2), 0);
        note.addView(Ui.text(this, getString(R.string.local_title), 14, Ui.GREEN, true), Ui.row(this, 0));
        note.addView(Ui.text(this, getString(R.string.local_detail), 13, Ui.MUTED, false), Ui.row(this, 5));
        note.addView(Ui.text(this, getString(R.string.dictionary_source), 12, Ui.MUTED, false), Ui.row(this, 12));
        return note;
    }

    private LinearLayout card(int fill, int border) {
        LinearLayout card = Ui.column(this);
        int padding = Ui.dp(this, 19);
        card.setPadding(padding, padding, padding, padding);
        card.setBackground(Ui.shape(this, fill, 23, border));
        return card;
    }

    private boolean serviceEnabled() {
        AccessibilityManager manager = getSystemService(AccessibilityManager.class);
        ComponentName service = new ComponentName(this, WordPickerService.class);
        for (AccessibilityServiceInfo info :
                manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)) {
            if (service.equals(ComponentName.unflattenFromString(info.getId()))) {
                return true;
            }
        }
        return false;
    }

    private void openPractice() {
        if (practiceSheet == null) {
            WordQuery query = WordQuery.from(getString(R.string.practice_word));
            practiceSheet = new LookupSheet(this, query, this::closePractice,
                    LearningEvent.Source.SAMPLE, false, null);
            root.addView(practiceSheet, new FrameLayout.LayoutParams(-1, -1));
            practiceSheet.requestFocus();
            setLightSystemBars(false);
        }
    }

    private void closePractice() {
        if (practiceSheet != null) {
            root.removeView(practiceSheet);
            practiceSheet = null;
            setLightSystemBars(true);
        }
    }

    private void setLightSystemBars(boolean light) {
        int bars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        getWindow().getInsetsController().setSystemBarsAppearance(light ? bars : 0, bars);
    }
}
