package cn.wordedge.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteOpenHelper;
import android.util.Log;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Function;

final class WordHistory extends SQLiteOpenHelper {
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final String TABLE = "word_history";
    private static final String[] COLUMNS = {"word_key", "display_word", "lookup_count", "saved_at"};
    private static final Set<Runnable> listeners = new LinkedHashSet<>();
    private static WordHistory instance;

    private WordHistory(Context context) {
        super(context, "word-history.db", null, 7);
    }

    @Override
    public void onCreate(SQLiteDatabase database) {
        database.execSQL("""
                CREATE TABLE word_history (
                    word_key TEXT PRIMARY KEY NOT NULL,
                    display_word TEXT NOT NULL,
                    lookup_count INTEGER NOT NULL DEFAULT 0,
                    last_lookup INTEGER NOT NULL DEFAULT 0,
                    saved_at INTEGER NOT NULL DEFAULT 0
                )
                """);
        database.execSQL("""
                CREATE TABLE study_days (
                    day TEXT NOT NULL,
                    word_key TEXT NOT NULL,
                    PRIMARY KEY (day, word_key)
                ) WITHOUT ROWID
                """);
        StudyPlan.createSchema(database);
        SpellingHistory.createSchema(database);
        createLearningEvents(database);
        Memory.install(database);
        LearningEvent.addAudioSchema(database);
        SyncStore.create(database);
    }

    @Override
    public void onUpgrade(SQLiteDatabase database, int oldVersion, int newVersion) {
        upgradeSchema(database, oldVersion);
    }

    static void upgradeSchema(SQLiteDatabase database, int oldVersion) {
        if (oldVersion == 1) {
            StudyPlan.createSchema(database);
        }
        if (oldVersion < 3) {
            SpellingHistory.createSchema(database);
            SpellingHistory.restoreLegacy(database);
        }
        if (oldVersion < 4) {
            createLearningEvents(database);
            database.execSQL("""
                    INSERT OR IGNORE INTO word_history(word_key, display_word)
                    SELECT word_key, display_word FROM learning_words
                    """);
            database.execSQL("""
                    INSERT OR IGNORE INTO spelling_history(day, word_key, kind)
                    SELECT day, word_key, 0 FROM study_days
                    """);
            database.execSQL("""
                    INSERT OR IGNORE INTO study_days(day, word_key)
                    SELECT day, word_key FROM spelling_history
                    """);
        }
        if (oldVersion < 5) {
            Memory.install(database);
        }
        if (oldVersion < 6) {
            LearningEvent.addAudioSchema(database);
        }
        if (oldVersion < 7) SyncStore.create(database);
    }

    private static void createLearningEvents(SQLiteDatabase database) {
        database.execSQL("ALTER TABLE learning_words ADD COLUMN source TEXT NOT NULL DEFAULT 'LEGACY'");
        LearningEvent.createSchema(database);
    }

    static void lookup(Context context, WordQuery query, String id, LearningEvent.Source source,
            Consumer<Details> onResult) {
        execute(context, database -> {
            SyncStore.requireWritable();
            database.beginTransaction();
            try {
                LearningEvent.Time time = LearningEvent.Time.now();
                recordLookup(database, query, id, source, time);
                Details details = details(database, query, time);
                database.setTransactionSuccessful();
                return details;
            } finally {
                database.endTransaction();
            }
        }, recorded -> {
            onResult.accept(recorded);
            if (recorded != null) notifyChanged();
        });
    }

    private static void recordLookup(SQLiteDatabase database, WordQuery query, String id,
            LearningEvent.Source source, LearningEvent.Time time) {
        if (LearningEvent.record(database, id, query, source, LearningEvent.Type.LOOKUP,
                null, time, 0, 0, false, false)) {
            insertIfMissing(database, query);
            database.execSQL("""
                    UPDATE word_history
                    SET lookup_count = lookup_count + 1, last_lookup = MAX(last_lookup, ?), display_word = ?
                    WHERE word_key = ?
                    """, new Object[]{time.millis(), query.display, query.key});
            SyncStore.event(database, id, null);
        }
    }

    static void get(Context context, WordQuery query, Consumer<Details> onResult) {
        execute(context, database -> details(database, query, LearningEvent.Time.now()), onResult);
    }

    static void join(Context context, WordQuery query, String id, LearningEvent.Source source,
            Consumer<Details> onResult) {
        execute(context, database -> {
            SyncStore.requireWritable();
            database.beginTransaction();
            try {
                LearningEvent.Time time = LearningEvent.Time.now();
                boolean joined = false;
                if (LearningEvent.record(database, id, query, source, LearningEvent.Type.JOIN,
                        null, time, 0, 0, false, false)) {
                    joined = todayKind(database, query, time) == SpellingHistory.ALL;
                    if (source == LearningEvent.Source.MANUAL) {
                        recordLookup(database, query, id + "/lookup", source, time);
                    }
                    recordLearning(database, query, source, time);
                    if (source == LearningEvent.Source.FAVORITES || source == LearningEvent.Source.MANUAL) {
                        database.execSQL("UPDATE word_history SET saved_at = ? WHERE word_key = ?",
                                new Object[]{time.millis(), query.key});
                        SyncStore.favorite(database, query.key, true);
                    }
                    SyncStore.event(database, id, null);
                }
                Details details = details(database, query, time, joined);
                database.setTransactionSuccessful();
                return details;
            } finally {
                database.endTransaction();
            }
        }, recorded -> {
            onResult.accept(recorded);
            if (recorded != null) notifyChanged();
        });
    }

    static void removeSaved(Context context, WordQuery query, Consumer<Details> onResult) {
        execute(context, database -> {
            SyncStore.requireWritable();
            database.beginTransaction();
            try {
                database.execSQL("UPDATE word_history SET saved_at = 0 WHERE word_key = ?", new Object[]{query.key});
                SyncStore.favorite(database, query.key, false);
                Details result = details(database, query, LearningEvent.Time.now());
                database.setTransactionSuccessful();
                return result;
            } finally { database.endTransaction(); }
        }, recorded -> {
            onResult.accept(recorded);
            if (recorded != null) notifyChanged();
        });
    }

    static void list(Context context, boolean savedOnly, Consumer<List<Entry>> onResult) {
        execute(context, database -> {
            String where = savedOnly ? "saved_at > 0" : "lookup_count > 0";
            String order = savedOnly ? "saved_at DESC, word_key" : "last_lookup DESC, word_key";
            List<Entry> items = new ArrayList<>();
            try (Cursor cursor = database.query(TABLE, COLUMNS, where, null, null, null, order)) {
                while (cursor.moveToNext()) {
                    items.add(readRow(cursor));
                }
            }
            return items;
        }, onResult);
    }

    static void listDays(Context context, Consumer<List<Day>> onResult) {
        execute(context, database -> {
            List<Day> days = new ArrayList<>();
            try (Cursor cursor = database.rawQuery("""
                    WITH activity AS (
                        SELECT day, COUNT(result) AS attempts,
                            SUM(type IN ('SPELL','LISTEN_SPELL') AND independent = 1
                                AND result = 'RIGHT') AS correct,
                            SUM(type IN ('SPELL','LISTEN_SPELL') AND independent = 1
                                AND result = 'WRONG') AS incorrect,
                            SUM(type IN ('SPELL','LISTEN_SPELL') AND result = 'HINTED') AS hinted,
                            SUM(type IN ('SPELL','LISTEN_SPELL') AND result = 'REVEALED') AS revealed
                        FROM learning_events WHERE result IS NOT NULL GROUP BY day
                    ), first_tasks AS (
                        SELECT MIN(day) AS day FROM learning_events WHERE formal=1 GROUP BY COALESCE(task_id,id)
                    ), tasks AS (
                        SELECT day,COUNT(*) AS total FROM first_tasks GROUP BY day
                    ), words AS (
                        SELECT day, COUNT(*) AS total, SUM(kind = 1) AS learned,
                            SUM(kind = 2) AS reviewed, SUM(kind = 0) AS legacy
                        FROM spelling_history GROUP BY day
                    )
                    SELECT w.day, w.total, learned, reviewed, legacy, COALESCE(attempts, 0),
                        COALESCE(t.total, 0), COALESCE(correct, 0), COALESCE(incorrect, 0),
                        COALESCE(hinted, 0), COALESCE(revealed, 0)
                    FROM words w LEFT JOIN activity a ON a.day = w.day
                    LEFT JOIN tasks t ON t.day=w.day ORDER BY w.day DESC
                    """, null)) {
                while (cursor.moveToNext()) {
                    days.add(new Day(cursor.getString(0), cursor.getInt(1), cursor.getInt(2),
                            cursor.getInt(3), cursor.getInt(4), cursor.getInt(5), cursor.getInt(6),
                            cursor.getInt(7), cursor.getInt(8), cursor.getInt(9), cursor.getInt(10)));
                }
            }
            return days;
        }, onResult);
    }

    static void addListener(Runnable listener) {
        listeners.add(listener);
    }

    static void practiceStats(Context context, String day, Consumer<List<PracticeStats>> onResult) {
        execute(context, database -> {
            List<PracticeStats> result = new ArrayList<>();
            try (Cursor cursor = database.rawQuery("""
                    SELECT type, SUM(result = 'RIGHT'), SUM(result = 'WRONG'),
                        SUM(result = 'HINTED'), SUM(result = 'REVEALED'), SUM(result = 'HARD')
                    FROM learning_events WHERE day = ? AND result IS NOT NULL
                    GROUP BY type ORDER BY type
                    """, new String[]{day})) {
                while (cursor.moveToNext()) {
                    result.add(new PracticeStats(LearningEvent.Type.valueOf(cursor.getString(0)),
                            cursor.getInt(1), cursor.getInt(2), cursor.getInt(3),
                            cursor.getInt(4), cursor.getInt(5)));
                }
            }
            return result;
        }, onResult);
    }

    static void removeListener(Runnable listener) {
        listeners.remove(listener);
    }

    static void notifyChanged() {
        for (Runnable listener : new ArrayList<>(listeners)) {
            listener.run();
        }
    }

    static void recordDay(SQLiteDatabase database, String day, String key) {
        ContentValues values = new ContentValues();
        values.put("day", day);
        values.put("word_key", key);
        database.insertWithOnConflict("study_days", null, values, SQLiteDatabase.CONFLICT_IGNORE);
    }

    static void recordLearning(SQLiteDatabase database, WordQuery query, LearningEvent.Source source,
            LearningEvent.Time time) {
        insertIfMissing(database, query);
        long today = time.date().toEpochDay();
        database.execSQL("""
                INSERT OR IGNORE INTO learning_words
                    (word_key, display_word, first_day, due_day, level, last_feedback, source)
                VALUES (?, ?, ?, ?, 0, 2, ?)
                """, new Object[]{query.key, query.display, today, today + 1, source.name()});
        long first = DatabaseUtils.longForQuery(database,
                "SELECT first_day FROM learning_words WHERE word_key = ?", new String[]{query.key});
        recordDay(database, time.day(), query.key);
        SpellingHistory.record(database, time.day(), query.key, first != today);
        Memory.ensure(database, query.key, LearningEvent.Type.RECALL, time.millis());
    }

    private static void insertIfMissing(SQLiteDatabase database, WordQuery query) {
        ContentValues values = new ContentValues();
        values.put("word_key", query.key);
        values.put("display_word", query.display);
        database.insertWithOnConflict(TABLE, null, values, SQLiteDatabase.CONFLICT_IGNORE);
    }

    private static Entry read(SQLiteDatabase database, WordQuery query) {
        try (Cursor cursor = database.query(TABLE, COLUMNS, "word_key = ?",
                new String[]{query.key}, null, null, null)) {
            return cursor.moveToFirst() ? readRow(cursor)
                    : new Entry(query.key, query.display, 0, false);
        }
    }

    private static Entry readRow(Cursor cursor) {
        return new Entry(cursor.getString(0), cursor.getString(1),
                cursor.getLong(2), cursor.getLong(3) != 0);
    }

    private static int todayKind(SQLiteDatabase database, WordQuery query, LearningEvent.Time time) {
        try (Cursor cursor = database.rawQuery(
                "SELECT kind FROM spelling_history WHERE word_key = ? AND day = ?",
                new String[]{query.key, time.day()})) {
            return cursor.moveToFirst() ? cursor.getInt(0) : SpellingHistory.ALL;
        }
    }

    private static Details details(SQLiteDatabase database, WordQuery query, LearningEvent.Time time) {
        return details(database, query, time, false);
    }

    private static Details details(SQLiteDatabase database, WordQuery query, LearningEvent.Time time,
            boolean joined) {
        LearningEvent.Source source = null;
        String firstDay = null;
        try (Cursor cursor = database.rawQuery("""
                SELECT source, date(first_day * 86400, 'unixepoch')
                FROM learning_words WHERE word_key = ?
                """, new String[]{query.key})) {
            if (cursor.moveToFirst()) {
                source = LearningEvent.Source.valueOf(cursor.getString(0));
                firstDay = cursor.getString(1);
            }
        }
        long dueAt = 0;
        Memory.Phase phase = null;
        try (Cursor cursor = database.rawQuery("""
                SELECT MIN(due_at, COALESCE(practice_at, due_at)) AS ready_at,
                    CASE WHEN practice_at <= due_at THEN 'RELEARNING' ELSE phase END
                FROM memory_states WHERE word_key = ? ORDER BY ready_at LIMIT 1
                """, new String[]{query.key})) {
            if (cursor.moveToFirst()) {
                dueAt = cursor.getLong(0);
                phase = Memory.Phase.valueOf(cursor.getString(1));
            }
        }
        return new Details(read(database, query), time.day(), todayKind(database, query, time),
                source, firstDay, joined, dueAt, phase);
    }

    static <T> void execute(Context context, Function<SQLiteDatabase, T> action,
            Consumer<T> onResult) {
        Context app = context.getApplicationContext();
        IO.execute(() -> {
            T result;
            try {
                if (instance == null) {
                    instance = new WordHistory(app);
                }
                SQLiteDatabase database = instance.getWritableDatabase();
                SyncStore.initialize(database, app);
                Preferences.refresh(database);
                result = action.apply(database);
                Preferences.refresh(database);
            } catch (SQLiteException error) {
                Log.w("WordHistory", "Could not access word history", error);
                result = null;
            }
            T completed = result;
            app.getMainExecutor().execute(() -> onResult.accept(completed));
        });
    }

    static <T> T blocking(Context context, Function<SQLiteDatabase,T> action) {
        java.util.concurrent.CompletableFuture<T> result = new java.util.concurrent.CompletableFuture<>();
        IO.execute(() -> {
            try {
                if (instance == null) instance = new WordHistory(context.getApplicationContext());
                SQLiteDatabase database = instance.getWritableDatabase();
                SyncStore.initialize(database,context);
                T value=action.apply(database); Preferences.refresh(database); result.complete(value);
            } catch (Throwable error) { result.completeExceptionally(error); }
        });
        return result.join();
    }

    static final class Entry {
        final String key;
        final String word;
        final long lookupCount;
        final boolean saved;

        Entry(String key, String word, long lookupCount, boolean saved) {
            this.key = key;
            this.word = word;
            this.lookupCount = lookupCount;
            this.saved = saved;
        }
    }

    record Details(Entry entry, String day, int kind, LearningEvent.Source source,
                   String firstDay, boolean joined, long dueAt, Memory.Phase phase) {
        boolean recorded() {
            return kind != SpellingHistory.ALL;
        }
    }

    record PracticeStats(LearningEvent.Type type, int correct, int incorrect, int hinted,
                         int revealed, int difficult) {}

    record Day(String date, int wordCount, int learned, int reviewed, int legacy,
               int attempts, int tasks, int correct, int incorrect, int hinted, int revealed) {
        String spellingRate() {
            int total = correct + incorrect;
            return total == 0 ? "—" : Math.round(100.0 * correct / total) + "%";
        }
    }
}
