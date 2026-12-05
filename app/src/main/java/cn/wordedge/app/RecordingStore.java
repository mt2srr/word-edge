package cn.wordedge.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.os.StatFs;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;

final class RecordingStore {
    static final ExecutorService WORK = Executors.newFixedThreadPool(3);
    private static final ExecutorService DOWNLOADS = Executors.newFixedThreadPool(3);
    private static final long DISCOVERY_TTL = 7L * 24 * 60 * 60 * 1000;
    private static RecordingStore instance;
    final Context context;
    final RecordingCatalog catalog;
    final File directory;
    final Object lock = new Object();
    private final RecordingDatabase database;
    private final Map<String, CompletableFuture<File>> downloading = new HashMap<>();
    private final Map<String, Integer> leases = new HashMap<>();

    record Search(List<RecordingCatalog.Clip> clips, boolean ambiguous, long checkedAt, long retryAt,
                  boolean confirmedMissing) {}

    static final class Lease implements AutoCloseable {
        final File file;
        private final RecordingStore store;
        private final String id;
        private boolean closed;

        Lease(RecordingStore store, File file, String id) {
            this.store = store;
            this.file = file;
            this.id = id;
        }

        @Override
        public void close() {
            synchronized (store.lock) {
                if (closed) return;
                closed = true;
                store.leases.computeIfPresent(id, (key, count) -> count == 1 ? null : count - 1);
            }
            WORK.execute(store::trim);
        }
    }

    private RecordingStore(Context context) {
        this.context = context.getApplicationContext();
        directory = new File(this.context.getFilesDir(), "recordings");
        catalog = RecordingCatalog.get(this.context);
        database = new RecordingDatabase(this.context);
    }

    static synchronized RecordingStore get(Context context) {
        if (instance == null) instance = new RecordingStore(context);
        return instance;
    }

    static <T> void background(Context context, Callable<T> action, BiConsumer<T, Exception> callback) {
        Context app = context.getApplicationContext();
        WORK.execute(() -> {
            T value = null;
            Exception failure = null;
            try {
                value = action.call();
            } catch (Exception error) {
                failure = error;
            }
            T result = value;
            Exception error = failure;
            app.getMainExecutor().execute(() -> callback.accept(result, error));
        });
    }

    SQLiteDatabase db() {
        return database.getWritableDatabase();
    }

    Search find(String key) {
        List<RecordingCatalog.Clip> indexed = catalog.clips(key);
        if (!indexed.isEmpty()) return new Search(indexed, catalog.ambiguous(key), 0, 0, false);
        try (Cursor cursor = db().rawQuery("""
                SELECT data, ambiguous, checked_at, retry_at, missing FROM discovery WHERE word_key=?
                """, new String[]{key})) {
            if (!cursor.moveToFirst()) return new Search(List.of(), catalog.ambiguous(key), 0, 0, false);
            List<RecordingCatalog.Clip> clips = new ArrayList<>();
            JSONArray array = new JSONArray(cursor.getString(0));
            for (int i = 0; i < array.length(); i++) {
                RecordingCatalog.Clip clip = RecordingCatalog.Clip.parse(array.getJSONObject(i));
                if (clip.valid() && clip.word().equals(key)) clips.add(clip);
            }
            return new Search(List.copyOf(clips), catalog.ambiguous(key) || cursor.getInt(1) != 0,
                    cursor.getLong(2), cursor.getLong(3), cursor.getInt(4) != 0);
        } catch (JSONException | IllegalArgumentException error) {
            Log.w("RecordingStore", "Invalid cached pronunciation data", error);
            return new Search(List.of(), catalog.ambiguous(key), 0, 0, false);
        }
    }

    Search discover(WordQuery query, Search previous) throws IOException {
        long now = System.currentTimeMillis();
        if (previous.retryAt() > now || previous.confirmedMissing()
                && now - previous.checkedAt() < DISCOVERY_TTL) return previous;
        try {
            RecordingDiscovery.Result result = RecordingDiscovery.lookup(context, query);
            Search found = new Search(result.clips(), result.ambiguous(), now, 0, result.clips().isEmpty());
            saveDiscovery(query.key, found);
            return found;
        } catch (IOException error) {
            long retryAt = error instanceof RecordingNetwork.Failure failure
                    ? failure.retryAt : now + 15000;
            saveDiscovery(query.key, new Search(previous.clips(), previous.ambiguous(),
                    previous.checkedAt(), retryAt, false));
            throw error;
        }
    }

    private void saveDiscovery(String key, Search search) throws IOException {
        JSONArray items = new JSONArray();
        try {
            for (RecordingCatalog.Clip clip : search.clips()) items.put(clip.json());
        } catch (JSONException error) {
            throw new IOException("Could not save pronunciation metadata", error);
        }
        db().execSQL("""
                INSERT OR REPLACE INTO discovery(word_key,data,ambiguous,checked_at,retry_at,missing)
                VALUES (?,?,?,?,?,?)
                """, new Object[]{key, items.toString(), search.ambiguous() ? 1 : 0,
                search.checkedAt(), search.retryAt(), search.confirmedMissing() ? 1 : 0});
    }

    List<RecordingCatalog.Clip> choose(Search search, String variant, boolean test) {
        RecordingOptions.Accent preferred = RecordingOptions.accent(context);
        boolean alternate = RecordingOptions.otherAccents(context);
        List<RecordingCatalog.Clip> result = new ArrayList<>();
        for (RecordingCatalog.Clip clip : search.clips()) {
            if (clip.accent() != preferred && !alternate) continue;
            if (test && search.ambiguous() && (variant.isEmpty() || !clip.variant().equals(variant))) continue;
            if (!test && !variant.isEmpty() && !clip.variant().equals(variant)) continue;
            result.add(clip);
        }
        result.sort(Comparator.comparing((RecordingCatalog.Clip clip) -> clip.accent() != preferred)
                .thenComparing(clip -> !local(clip))
                .thenComparing(clip -> clip.accent() == RecordingOptions.Accent.EN)
                .thenComparing(RecordingCatalog.Clip::variant));
        return result;
    }

    static boolean canListen(Context context, String word) {
        RecordingOptions.Mode mode = RecordingOptions.mode(context);
        if (mode == RecordingOptions.Mode.SYSTEM) return Speech.available(context);
        RecordingStore store = get(context);
        Search search = store.find(word);
        if (search.ambiguous()) return false;
        boolean allowed = RecordingOptions.networkAllowed(context);
        for (RecordingCatalog.Clip clip : store.choose(search, "", true)) {
            if (allowed || store.local(clip)) return true;
        }
        return mode == RecordingOptions.Mode.PREFER && Speech.available(context);
    }

    boolean local(RecordingCatalog.Clip clip) {
        return catalog.bundled(clip.id()) || downloaded(clip);
    }

    boolean downloaded(RecordingCatalog.Clip clip) {
        File file = path(clip.id());
        return file.isFile() && file.length() == clip.bytes();
    }

    File path(String id) {
        if (!id.matches("[a-f0-9]{40}")) throw new IllegalArgumentException("Invalid recording id");
        return new File(directory, id);
    }

    CompletableFuture<Lease> fetch(RecordingCatalog.Clip clip, boolean allowDownload) {
        return file(clip, allowDownload).thenApplyAsync(file -> {
            synchronized (lock) {
                if (!file.isFile()) throw new CompletionException(new IOException("Recording was removed"));
                leases.merge(clip.id(), 1, Integer::sum);
                db().execSQL("UPDATE audio_files SET used_at=? WHERE id=?",
                        new Object[]{System.currentTimeMillis(), clip.id()});
                return new Lease(this, file, clip.id());
            }
        }, WORK);
    }

    CompletableFuture<File> file(RecordingCatalog.Clip clip, boolean allowDownload) {
        synchronized (lock) {
            CompletableFuture<File> existing = downloading.get(clip.id());
            if (existing != null) return existing;
            CompletableFuture<File> pending = new CompletableFuture<>();
            downloading.put(clip.id(), pending);
            DOWNLOADS.execute(() -> {
                try {
                    pending.complete(prepare(clip, allowDownload));
                } catch (IOException | RuntimeException error) {
                    pending.completeExceptionally(error);
                } finally {
                    synchronized (lock) {
                        downloading.remove(clip.id(), pending);
                    }
                }
            });
            return pending;
        }
    }

    private File prepare(RecordingCatalog.Clip clip, boolean allowDownload) throws IOException {
        synchronized (lock) {
            File ready = verified(clip);
            if (ready != null) return ready;
        }
        File temporary = temporary(clip.bytes());
        try {
            if (catalog.bundled(clip.id())) {
                try (InputStream input = context.getAssets().open(RecordingCatalog.BUNDLED + clip.id())) {
                    RecordingValidation.copy(input, temporary, clip);
                    return publish(clip, temporary);
                } catch (IOException error) {
                    if (!allowDownload) throw error;
                }
            }
            if (!allowDownload || !RecordingOptions.networkAllowed(context)) {
                throw new IOException("Recording not available offline");
            }
            downloadState(clip.id(), "downloading", "");
            try {
                RecordingNetwork.download(context, clip, temporary);
                File file = publish(clip, temporary);
                downloadState(clip.id(), "ready", "");
                return file;
            } catch (IOException error) {
                downloadState(clip.id(), "failed", error.getMessage());
                throw error;
            }
        } finally {
            Files.deleteIfExists(temporary.toPath());
        }
    }

    File temporary(long bytes) throws IOException {
        if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) {
            throw new IOException("Could not create recording directory");
        }
        if (new StatFs(directory.getPath()).getAvailableBytes() < bytes + 65536) {
            throw new IOException("Not enough storage for recording");
        }
        return File.createTempFile("recording-", ".part", directory);
    }

    File publish(RecordingCatalog.Clip clip, File temporary) throws IOException {
        synchronized (lock) {
            File target = path(clip.id());
            if (verified(clip) == null) {
                Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
                putFile(clip, target);
            }
            trim(RecordingOptions.cacheLimit(context), clip.id());
            return target;
        }
    }

    private File verified(RecordingCatalog.Clip clip) throws IOException {
        File file = path(clip.id());
        if (!file.isFile() || file.length() != clip.bytes()) return null;
        long valid = DatabaseUtils.longForQuery(db(), """
                SELECT COUNT(*) FROM audio_files WHERE id=? AND bytes=? AND modified=?
                """, new String[]{clip.id(), Long.toString(clip.bytes()), Long.toString(file.lastModified())});
        if (valid != 0) return file;
        try (InputStream input = new FileInputStream(file)) {
            if (!RecordingValidation.matches(input, clip)) return null;
        }
        putFile(clip, file);
        return file;
    }

    private void putFile(RecordingCatalog.Clip clip, File file) {
        ContentValues row = new ContentValues();
        row.put("id", clip.id());
        row.put("bytes", file.length());
        row.put("modified", file.lastModified());
        row.put("used_at", System.currentTimeMillis());
        db().insertWithOnConflict("audio_files", null, row, SQLiteDatabase.CONFLICT_REPLACE);
    }

    private void downloadState(String id, String state, String error) {
        db().execSQL("""
                INSERT OR REPLACE INTO downloads(id,state,detail,changed_at) VALUES (?,?,?,?)
                """, new Object[]{id, state, error == null ? "" : error, System.currentTimeMillis()});
    }

    long cacheBytes() {
        return DatabaseUtils.longForQuery(db(), """
                SELECT COALESCE(SUM(bytes),0) FROM audio_files f
                WHERE NOT EXISTS(SELECT 1 FROM pack_items p WHERE p.clip_id=f.id)
                """, null);
    }

    long fileBytes() {
        return DatabaseUtils.longForQuery(db(), "SELECT COALESCE(SUM(bytes),0) FROM audio_files", null);
    }

    void trim() {
        trim(RecordingOptions.cacheLimit(context), "");
    }

    void clearTemporary() {
        trim(0, "");
    }

    private void trim(long maximum, String keep) {
        synchronized (lock) {
            long remaining = cacheBytes();
            if (remaining <= maximum) return;
            try (Cursor cursor = db().rawQuery("""
                    SELECT f.id,f.bytes FROM audio_files f
                    WHERE NOT EXISTS(SELECT 1 FROM pack_items p WHERE p.clip_id=f.id)
                    ORDER BY f.used_at,f.id
                    """, null)) {
                while (remaining > maximum && cursor.moveToNext()) {
                    String id = cursor.getString(0);
                    if (id.equals(keep) || leases.containsKey(id) || downloading.containsKey(id)) continue;
                    if (deleteFile(id)) remaining -= cursor.getLong(1);
                }
            }
        }
    }

    void deleteIfUnreferenced(String id) {
        synchronized (lock) {
            if (leases.containsKey(id) || downloading.containsKey(id)) return;
            long refs = DatabaseUtils.longForQuery(db(), "SELECT COUNT(*) FROM pack_items WHERE clip_id=?",
                    new String[]{id});
            if (refs == 0) deleteFile(id);
        }
    }

    private boolean deleteFile(String id) {
        File file = path(id);
        if (file.exists() && !file.delete()) return false;
        db().delete("audio_files", "id=?", new String[]{id});
        db().delete("downloads", "id=?", new String[]{id});
        return true;
    }

    private static final class RecordingDatabase extends SQLiteOpenHelper {
        RecordingDatabase(Context context) {
            super(context, "recordings.db", null, 1);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL("""
                    CREATE TABLE audio_files(id TEXT PRIMARY KEY, bytes INTEGER NOT NULL,
                        modified INTEGER NOT NULL, used_at INTEGER NOT NULL)
                    """);
            db.execSQL("""
                    CREATE TABLE discovery(word_key TEXT PRIMARY KEY, data TEXT NOT NULL,
                        ambiguous INTEGER NOT NULL, checked_at INTEGER NOT NULL,
                        retry_at INTEGER NOT NULL, missing INTEGER NOT NULL)
                    """);
            db.execSQL("""
                    CREATE TABLE downloads(id TEXT PRIMARY KEY, state TEXT NOT NULL,
                        detail TEXT NOT NULL, changed_at INTEGER NOT NULL)
                    """);
            db.execSQL("""
                    CREATE TABLE packs(id TEXT PRIMARY KEY, catalog TEXT NOT NULL,
                        state TEXT NOT NULL)
                    """);
            db.execSQL("""
                    CREATE TABLE pack_items(pack_id TEXT NOT NULL, clip_id TEXT NOT NULL,
                        state TEXT NOT NULL, detail TEXT NOT NULL,
                        PRIMARY KEY(pack_id, clip_id)) WITHOUT ROWID
                    """);
            db.execSQL("CREATE INDEX pack_clip_reference ON pack_items(clip_id)");
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            throw new IllegalStateException("Unexpected recording database upgrade");
        }
    }
}
