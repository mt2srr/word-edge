package cn.wordedge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.Formatter;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.io.InputStream;

public final class RecordingPacksActivity extends Activity {
    private static final int IMPORT = 704;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = this::refresh;
    private RecordingPacks.Choice choice;
    private Button book;
    private Button accent;
    private Button start;
    private Button pause;
    private Button remove;
    private Button importPack;
    private TextView summary;
    private TextView status;
    private boolean active;
    private boolean busy;
    private int request;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        choice = state == null ? new RecordingPacks.Choice(ExamBook.selected(this), RecordingPacks.AccentGroup.BOTH)
                : RecordingPacks.Choice.parse(state.getString("pack"));
        FrameLayout root = Ui.page(this);
        LinearLayout page = Ui.pageColumn(this, root, R.string.recording_packs);
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = Ui.column(this);
        scroll.addView(content);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        book = button(content, R.string.study_books, this::chooseBook);
        accent = button(content, R.string.recording_accent, this::chooseAccent);
        summary = Ui.text(this, "", 15, Ui.INK, false);
        summary.setLineSpacing(Ui.dp(this, 5), 1);
        content.addView(summary, Ui.row(this, 16));
        status = Ui.text(this, "", 14, Ui.MUTED, true);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(status, Ui.row(this, 12));
        start = button(content, R.string.recording_pack_download, () -> operate((store, selected) ->
                RecordingPacks.start(store, selected)));
        pause = button(content, R.string.recording_pack_pause, () -> operate(RecordingPacks::pause));
        remove = button(content, R.string.recording_pack_delete, () -> operate(RecordingPacks::delete));
        importPack = button(content, R.string.recording_pack_import, this::openArchive);
        updateSelection();
    }

    @Override
    protected void onStart() {
        super.onStart();
        active = true;
        RecordingStore.background(this, () -> {
            RecordingPacks.reschedule(RecordingStore.get(this), false);
            return null;
        }, (ignored, error) -> {});
        refresh();
    }

    @Override
    protected void onStop() {
        active = false;
        request++;
        handler.removeCallbacks(tick);
        super.onStop();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("pack", choice.id());
    }

    private Button button(LinearLayout content, int label, Runnable click) {
        Button button = Ui.button(this, getString(label), Ui.GREEN, Ui.TINT);
        button.setOnClickListener(view -> click.run());
        content.addView(button, Ui.row(this, 8));
        return button;
    }

    private void chooseBook() {
        ExamBook[] books = ExamBook.values();
        String[] labels = new String[books.length];
        for (int i = 0; i < labels.length; i++) labels[i] = getString(books[i].label);
        new AlertDialog.Builder(this).setTitle(R.string.study_books).setItems(labels, (dialog, index) -> {
            choice = new RecordingPacks.Choice(books[index], choice.accent());
            updateSelection();
            refresh();
        }).show();
    }

    private void chooseAccent() {
        RecordingPacks.AccentGroup[] accents = RecordingPacks.AccentGroup.values();
        String[] labels = new String[accents.length];
        for (int i = 0; i < labels.length; i++) labels[i] = getString(accents[i].label);
        new AlertDialog.Builder(this).setTitle(R.string.recording_accent).setItems(labels, (dialog, index) -> {
            choice = new RecordingPacks.Choice(choice.book(), accents[index]);
            updateSelection();
            refresh();
        }).show();
    }

    private void updateSelection() {
        book.setText(getString(R.string.recording_pack_book, getString(choice.book().label)));
        accent.setText(getString(R.string.recording_accent_value, getString(choice.accent().label)));
        start.setEnabled(false);
        pause.setVisibility(View.GONE);
        remove.setVisibility(View.GONE);
    }

    private void refresh() {
        handler.removeCallbacks(tick);
        if (!active || busy) return;
        int current = ++request;
        RecordingPacks.Choice selected = choice;
        RecordingStore.background(this, () -> RecordingPacks.progress(RecordingStore.get(this), selected),
                (progress, error) -> {
                    if (!active || current != request || busy) return;
                    if (progress == null) {
                        status.setText(R.string.recording_pack_error);
                    } else {
                        render(progress);
                    }
                    handler.postDelayed(tick, 1500);
                });
    }

    private void render(RecordingPacks.Progress progress) {
        RecordingPacks.Plan plan = progress.plan();
        summary.setText(getString(R.string.recording_pack_summary, plan.total(), plan.matched(), plan.us(), plan.gb(),
                plan.total() - plan.matched(), plan.total() - plan.selected(), progress.readyWords(), plan.selected(),
                progress.files(), plan.clips().size(), size(progress.bytes()), size(progress.remaining()),
                size(progress.totalStored()), size(progress.temporary())));
        String state = progress.state();
        boolean queued = "queued".equals(state) || "running".equals(state);
        if (queued) {
            status.setText(RecordingOptions.networkAllowed(this)
                    ? R.string.recording_pack_working : R.string.recording_pack_waiting);
        } else if ("complete".equals(state) && progress.remaining() == 0) {
            status.setText(R.string.recording_pack_complete);
        } else if ("space".equals(state)) {
            status.setText(R.string.recording_storage_low);
        } else if (progress.failed() > 0) {
            status.setText(getString(R.string.recording_pack_failures, progress.failed()));
        } else {
            status.setText("paused".equals(state) ? R.string.recording_pack_paused : R.string.recording_pack_available);
        }
        start.setText(progress.failed() > 0 ? R.string.recording_pack_retry
                : "paused".equals(state) ? R.string.recording_pack_continue : R.string.recording_pack_download);
        start.setVisibility(queued || "complete".equals(state) && progress.remaining() == 0 ? View.GONE : View.VISIBLE);
        start.setEnabled(!plan.clips().isEmpty());
        pause.setVisibility(queued ? View.VISIBLE : View.GONE);
        remove.setVisibility("none".equals(state) ? View.GONE : View.VISIBLE);
    }

    private String size(long bytes) {
        return Formatter.formatFileSize(this, bytes);
    }

    private interface Change {
        void run(RecordingStore store, RecordingPacks.Choice choice) throws IOException;
    }

    private void operate(Change change) {
        RecordingPacks.Choice selected = choice;
        begin();
        RecordingStore.background(this, () -> {
            change.run(RecordingStore.get(this), selected);
            return null;
        }, (ignored, error) -> end(error));
    }

    private void begin() {
        busy = true;
        request++;
        handler.removeCallbacks(tick);
        book.setEnabled(false);
        accent.setEnabled(false);
        importPack.setEnabled(false);
        start.setEnabled(false);
        pause.setEnabled(false);
        remove.setEnabled(false);
        status.setText(R.string.entry_saving);
    }

    private void end(Exception error) {
        if (isDestroyed() || isFinishing()) return;
        busy = false;
        book.setEnabled(true);
        accent.setEnabled(true);
        importPack.setEnabled(true);
        pause.setEnabled(true);
        remove.setEnabled(true);
        if (error != null) {
            Toast.makeText(this, R.string.recording_pack_error, Toast.LENGTH_LONG).show();
        }
        refresh();
    }

    @SuppressWarnings("deprecation")
    private void openArchive() {
        Intent select = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                .addCategory(Intent.CATEGORY_OPENABLE);
        try {
            startActivityForResult(select, IMPORT);
        } catch (android.content.ActivityNotFoundException error) {
            Toast.makeText(this, R.string.recording_pack_error, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != IMPORT || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri file = data.getData();
        begin();
        RecordingStore.background(this, () -> {
            try (InputStream input = getContentResolver().openInputStream(file)) {
                if (input == null) throw new IOException("Could not open archive");
                return RecordingPacks.importPack(RecordingStore.get(this), input);
            }
        }, (imported, error) -> {
            if (isFinishing() || isDestroyed()) return;
            if (imported != null) {
                choice = imported;
                updateSelection();
                Toast.makeText(this, R.string.recording_pack_imported, Toast.LENGTH_SHORT).show();
            }
            end(error);
        });
    }
}
