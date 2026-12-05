package cn.wordedge.app;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.PersistableBundle;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

final class RecordingPacks {
    enum AccentGroup {
        US(R.string.recording_us), GB(R.string.recording_gb), BOTH(R.string.recording_both);

        final int label;

        AccentGroup(int label) {
            this.label = label;
        }

        boolean includes(RecordingOptions.Accent accent) {
            return this == BOTH ? accent != RecordingOptions.Accent.EN : name().equals(accent.name());
        }
    }

    record Choice(ExamBook book, AccentGroup accent) {
        String id() {
            return book.id + "/" + accent.name();
        }

        int jobId() {
            return 7040 + book.ordinal() * AccentGroup.values().length + accent.ordinal();
        }

        static Choice parse(String id) {
            if (id == null) throw new IllegalArgumentException("Missing recording pack");
            String[] parts = id.split("/", -1);
            if (parts.length == 2) {
                for (ExamBook book : ExamBook.values()) {
                    if (book.id.equals(parts[0])) return new Choice(book, AccentGroup.valueOf(parts[1]));
                }
            }
            throw new IllegalArgumentException("Unknown recording pack");
        }
    }

    record Plan(Map<String, RecordingCatalog.Clip> clips, Map<String, Set<String>> wordsForClip,
                int total, int matched, int us, int gb, int selected) {}

    record Progress(Plan plan, String state, int readyWords, int files, int failed, long bytes,
                    long remaining, long totalStored, long temporary) {}

    private RecordingPacks() {}

    static Plan plan(RecordingStore store, Choice choice) throws IOException {
        Map<String, RecordingCatalog.Clip> clips = new LinkedHashMap<>();
        Map<String, Set<String>> words = new LinkedHashMap<>();
        int matched = 0;
        int us = 0;
        int gb = 0;
        int selected = 0;
        List<WordQuery> members = choice.book.words(store.context);
        for (WordQuery word : members) {
            List<RecordingCatalog.Clip> recordings = store.catalog.clips(word.key);
            if (!recordings.isEmpty()) matched++;
            boolean hasUs = false;
            boolean hasGb = false;
            boolean included = false;
            for (RecordingCatalog.Clip clip : recordings) {
                hasUs |= clip.accent() == RecordingOptions.Accent.US;
                hasGb |= clip.accent() == RecordingOptions.Accent.GB;
                if (choice.accent.includes(clip.accent())) {
                    included = true;
                    clips.putIfAbsent(clip.id(), clip);
                    words.computeIfAbsent(clip.id(), ignored -> new HashSet<>()).add(word.key);
                }
            }
            if (hasUs) us++;
            if (hasGb) gb++;
            if (included) selected++;
        }
        return new Plan(clips, words, members.size(), matched, us, gb, selected);
    }

    static Progress progress(RecordingStore store, Choice choice) throws IOException {
        Plan plan = plan(store, choice);
        Set<String> words = new HashSet<>();
        int files = 0;
        long bytes = 0;
        long remaining = 0;
        for (RecordingCatalog.Clip clip : plan.clips.values()) {
            if (store.local(clip)) {
                files++;
                words.addAll(plan.wordsForClip.get(clip.id()));
                if (store.downloaded(clip)) bytes += clip.bytes();
            } else {
                remaining += clip.bytes();
            }
        }
        int failed = 0;
        try (Cursor cursor = store.db().rawQuery(
                "SELECT COUNT(*) FROM pack_items WHERE pack_id=? AND state='failed'", new String[]{choice.id()})) {
            if (cursor.moveToFirst()) failed = cursor.getInt(0);
        }
        return new Progress(plan, state(store, choice), words.size(), files, failed, bytes,
                remaining, store.fileBytes(), store.cacheBytes());
    }

    static void start(RecordingStore store, Choice choice) throws IOException {
        Plan plan = plan(store, choice);
        if (plan.clips.isEmpty()) throw new IOException("There are no recordings in this pack");
        if (plan.clips.values().stream().allMatch(store::local)) {
            register(store, choice, plan, "queued");
            finish(store, choice, plan, "complete");
            return;
        }
        register(store, choice, plan, "queued");
        schedule(store.context, choice);
    }

    private static void register(RecordingStore store, Choice choice, Plan plan, String state) {
        synchronized (store.lock) {
            SQLiteDatabase database = store.db();
            database.beginTransaction();
            try {
                database.execSQL("INSERT OR REPLACE INTO packs(id,catalog,state) VALUES(?,?,?)",
                        new Object[]{choice.id(), store.catalog.version, state});
                for (RecordingCatalog.Clip clip : plan.clips.values()) {
                    database.execSQL("""
                            INSERT OR REPLACE INTO pack_items(pack_id,clip_id,state,detail) VALUES(?,?,?,'')
                            """, new Object[]{choice.id(), clip.id(), store.local(clip) ? "ready" : "pending"});
                }
                database.setTransactionSuccessful();
            } finally {
                database.endTransaction();
            }
        }
    }

    static void pause(RecordingStore store, Choice choice) {
        setState(store, choice, "paused");
        store.context.getSystemService(JobScheduler.class).cancel(choice.jobId());
    }

    static void delete(RecordingStore store, Choice choice) {
        pause(store, choice);
        synchronized (store.lock) {
            List<String> ids = itemIds(store, choice);
            SQLiteDatabase database = store.db();
            database.beginTransaction();
            try {
                database.delete("pack_items", "pack_id=?", new String[]{choice.id()});
                database.delete("packs", "id=?", new String[]{choice.id()});
                database.setTransactionSuccessful();
            } finally {
                database.endTransaction();
            }
            for (String id : ids) store.deleteIfUnreferenced(id);
        }
    }

    static void reschedule(RecordingStore store, boolean replace) {
        JobScheduler scheduler = store.context.getSystemService(JobScheduler.class);
        try (Cursor cursor = store.db().rawQuery("SELECT id FROM packs WHERE state IN ('queued','running')", null)) {
            while (cursor.moveToNext()) {
                Choice choice = Choice.parse(cursor.getString(0));
                if (replace || scheduler.getPendingJob(choice.jobId()) == null) schedule(store.context, choice);
            }
        }
    }

    private static void schedule(Context context, Choice choice) {
        PersistableBundle extras = new PersistableBundle();
        extras.putString("pack", choice.id());
        JobInfo job = new JobInfo.Builder(choice.jobId(), new ComponentName(context, RecordingPackJob.class))
                .setExtras(extras)
                .setPersisted(true)
                .setRequiredNetworkType(RecordingOptions.mobile(context)
                        ? JobInfo.NETWORK_TYPE_ANY : JobInfo.NETWORK_TYPE_UNMETERED)
                .setBackoffCriteria(10000, JobInfo.BACKOFF_POLICY_LINEAR)
                .build();
        if (context.getSystemService(JobScheduler.class).schedule(job) != JobScheduler.RESULT_SUCCESS) {
            throw new IllegalStateException("Android did not accept the recording download job");
        }
    }

    static boolean run(RecordingStore store, Choice choice, BooleanSupplier stopped) throws IOException {
        if (!queued(store, choice)) return false;
        if (!RecordingOptions.networkAllowed(store.context)) return true;
        Plan plan = plan(store, choice);
        if (plan.clips.isEmpty()) {
            setState(store, choice, "failed");
            return false;
        }
        synchronized (store.lock) {
            if (!queued(store, choice)) return false;
            setState(store, choice, "running");
        }
        long deadline = SystemClock.elapsedRealtime() + 7 * 60000;
        int failed = 0;
        for (RecordingCatalog.Clip clip : plan.clips.values()) {
            if (stopped.getAsBoolean() || !queued(store, choice)) return false;
            if (SystemClock.elapsedRealtime() >= deadline || !RecordingOptions.networkAllowed(store.context)) {
                return true;
            }
            try {
                store.file(clip, true).get(35, TimeUnit.SECONDS);
                if (stopped.getAsBoolean() || !queued(store, choice)) return false;
                setItem(store, choice, clip.id(), "ready", "");
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                return true;
            } catch (TimeoutException error) {
                return true;
            } catch (ExecutionException error) {
                if (!RecordingOptions.networkAllowed(store.context)
                        || RecordingNetwork.retryAt() > System.currentTimeMillis()) return true;
                Throwable failure = error.getCause();
                String detail = failure == null ? "" : failure.getMessage();
                setItem(store, choice, clip.id(), "failed", detail);
                if (detail != null && (detail.contains("storage") || detail.contains("ENOSPC"))) {
                    finish(store, choice, plan, "space");
                    return false;
                }
                failed++;
            }
        }
        if (!stopped.getAsBoolean()) finish(store, choice, plan, failed > 0 ? "failed" : "complete");
        return false;
    }

    private static void finish(RecordingStore store, Choice choice, Plan plan, String status) {
        synchronized (store.lock) {
            if (!queued(store, choice)) return;
            setState(store, choice, status);
            if (!"complete".equals(status)) return;
            for (String id : itemIds(store, choice)) {
                if (plan.clips.containsKey(id)) continue;
                store.db().delete("pack_items", "pack_id=? AND clip_id=?", new String[]{choice.id(), id});
                store.deleteIfUnreferenced(id);
            }
        }
    }

    private static List<String> itemIds(RecordingStore store, Choice choice) {
        List<String> ids = new ArrayList<>();
        try (Cursor cursor = store.db().rawQuery("SELECT clip_id FROM pack_items WHERE pack_id=?",
                new String[]{choice.id()})) {
            while (cursor.moveToNext()) ids.add(cursor.getString(0));
        }
        return ids;
    }

    private static void setItem(RecordingStore store, Choice choice, String id, String state, String detail) {
        store.db().execSQL("""
                UPDATE pack_items SET state=?,detail=? WHERE pack_id=? AND clip_id=?
                """, new Object[]{state, detail == null ? "" : detail, choice.id(), id});
    }

    private static boolean queued(RecordingStore store, Choice choice) {
        String state = state(store, choice);
        return "queued".equals(state) || "running".equals(state);
    }

    static String state(RecordingStore store, Choice choice) {
        try (Cursor cursor = store.db().rawQuery("SELECT state FROM packs WHERE id=?", new String[]{choice.id()})) {
            return cursor.moveToFirst() ? cursor.getString(0) : "none";
        }
    }

    private static void setState(RecordingStore store, Choice choice, String state) {
        store.db().execSQL("UPDATE packs SET state=? WHERE id=?", new Object[]{state, choice.id()});
    }

    static Choice importPack(RecordingStore store, InputStream input) throws IOException {
        Map<String, File> staged = new LinkedHashMap<>();
        try (ZipInputStream archive = new ZipInputStream(input)) {
            ZipEntry first = archive.getNextEntry();
            if (first == null || !first.getName().equals("manifest.json") || first.isDirectory()) {
                throw new IOException("Recording pack manifest must be first");
            }
            JSONObject manifest = new JSONObject(new String(RecordingNetwork.read(archive, 1024 * 1024),
                    StandardCharsets.UTF_8));
            if (manifest.getInt("format") != 1 || !store.catalog.version.equals(manifest.getString("catalog"))) {
                throw new IOException("Recording pack uses a different catalog");
            }
            Choice choice = Choice.parse(manifest.getString("book") + "/" + manifest.getString("accent"));
            Plan plan = plan(store, choice);
            JSONArray list = manifest.getJSONArray("ids");
            if (list.length() == 0 || list.length() > plan.clips.size()) throw new IOException("Invalid recording list");
            Set<String> expected = new HashSet<>();
            for (int i = 0; i < list.length(); i++) {
                String id = list.getString(i);
                if (!plan.clips.containsKey(id) || !expected.add(id)) throw new IOException("Unknown or duplicate recording");
            }
            boolean sources = false;
            ZipEntry entry;
            while ((entry = archive.getNextEntry()) != null) {
                String name = entry.getName();
                if (name.equals("sources.tsv") && !sources && !entry.isDirectory()) {
                    RecordingNetwork.read(archive, 5 * 1024 * 1024);
                    sources = true;
                    continue;
                }
                if (!name.matches("audio/[0-9a-f]{40}") || entry.isDirectory()) {
                    throw new IOException("Invalid path in recording archive");
                }
                String id = name.substring(6);
                RecordingCatalog.Clip clip = plan.clips.get(id);
                if (!expected.remove(id) || clip == null) throw new IOException("Unexpected recording in archive");
                if (entry.getSize() >= 0 && entry.getSize() != clip.bytes()) {
                    throw new IOException("Unexpected recording size");
                }
                File temporary = store.temporary(clip.bytes());
                staged.put(id, temporary);
                RecordingValidation.copy(archive, temporary, clip);
            }
            if (!expected.isEmpty() || !sources) throw new IOException("Recording pack is incomplete");
            synchronized (store.lock) {
                pause(store, choice);
                SQLiteDatabase database = store.db();
                database.beginTransaction();
                try {
                    register(store, choice, plan, "paused");
                    for (Map.Entry<String, File> item : staged.entrySet()) {
                        store.publish(plan.clips.get(item.getKey()), item.getValue());
                        setItem(store, choice, item.getKey(), "ready", "");
                    }
                    if (plan.clips.values().stream().allMatch(store::local)) {
                        setState(store, choice, "complete");
                    }
                    database.setTransactionSuccessful();
                } finally {
                    database.endTransaction();
                }
            }
            return choice;
        } catch (JSONException | IllegalArgumentException error) {
            throw new IOException("Invalid recording archive", error);
        } finally {
            for (File temporary : staged.values()) Files.deleteIfExists(temporary.toPath());
        }
    }
}
