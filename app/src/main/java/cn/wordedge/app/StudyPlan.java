package cn.wordedge.app;

import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.util.Log;

import java.io.IOException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

final class StudyPlan {
    static final String MORE = "more_reviews";
    static final int DEFAULT_REVIEW_GOAL = 40;
    static final int DEFAULT_RETENTION = 90;
    private static final int DEFAULT_GOAL = 20;

    private StudyPlan() {}

    static void createSchema(SQLiteDatabase database) {
        database.execSQL("""
                CREATE TABLE learning_words (
                    word_key TEXT PRIMARY KEY NOT NULL,
                    display_word TEXT NOT NULL,
                    first_day INTEGER NOT NULL,
                    due_day INTEGER NOT NULL,
                    level INTEGER NOT NULL,
                    last_feedback INTEGER NOT NULL
                ) WITHOUT ROWID
                """);
        database.execSQL("CREATE INDEX learning_words_first_day ON learning_words(first_day)");
    }

    static int goal(Context context) {
        return Preferences.get(context).getInt(Preferences.STUDY_NEW_GOAL, DEFAULT_GOAL);
    }

    static int reviewGoal(Context context) {
        return Preferences.get(context).getInt(Preferences.STUDY_REVIEW_GOAL, DEFAULT_REVIEW_GOAL);
    }

    static int mix(Context context) {
        return Preferences.get(context).getInt(Preferences.STUDY_MIX, 2);
    }

    static int retention(Context context) {
        return Preferences.get(context).getInt(Preferences.STUDY_RETENTION, DEFAULT_RETENTION);
    }

    static void load(Context context, ExamBook book, int goal, Consumer<Day> onResult) {
        load(context, book, goal, false, 0, Set.of(), Set.of(), onResult);
    }

    static void load(Context context, ExamBook book, int goal, boolean extra, int reviewStreak,
            Set<String> skipped, Set<String> cappedShortWords, Consumer<Day> onResult) {
        Context app = context.getApplicationContext();
        WordHistory.execute(app, database -> {
            try {
                return buildDay(database, app, book.words(app), goal, extra, reviewStreak,
                        skipped, cappedShortWords);
            } catch (IOException error) {
                Log.w("StudyPlan", "Could not read " + book.id, error);
                return null;
            }
        }, onResult);
    }

    private static Day buildDay(SQLiteDatabase database, Context context, List<WordQuery> words,
            int goal, boolean extra, int reviewStreak, Set<String> skipped, Set<String> cappedShortWords) {
        LearningEvent.Time now = LearningEvent.Time.now();
        long today = now.date().toEpochDay();
        Set<String> learned = new HashSet<>();
        int learnedToday = 0;
        try (Cursor cursor = database.rawQuery("SELECT word_key, first_day FROM learning_words", null)) {
            while (cursor.moveToNext()) {
                learned.add(cursor.getString(0));
                if (cursor.getLong(1) == today) learnedToday++;
            }
        }
        List<Card> reviews = new ArrayList<>();
        long nextShortAt = 0;
        int dueCount = 0;
        int shortBlocked = 0;
        try (Cursor cursor = database.rawQuery("""
                WITH scheduled AS (
                    SELECT w.display_word, w.first_day, m.ability, m.reviews, m.phase, m.stability,
                        MIN(m.due_at, COALESCE(m.practice_at, m.due_at)) AS ready_at,
                        m.practice_at <= m.due_at AS supplement
                    FROM memory_states m JOIN learning_words w ON m.word_key = w.word_key
                )
                SELECT display_word, first_day, ability, reviews, phase, ready_at, supplement
                FROM scheduled
                WHERE ready_at <= ? OR phase IN ('LEARNING','RELEARNING') OR supplement
                ORDER BY phase = 'RELEARNING' DESC, ready_at, COALESCE(stability, 0), display_word
                """, new String[]{Long.toString(now.millis())})) {
            while (cursor.moveToNext()) {
                WordQuery word = WordQuery.from(cursor.getString(0));
                if (word == null) continue;
                Card card = new Card(word, cursor.getLong(1) == today,
                        LearningEvent.Type.valueOf(cursor.getString(2)), cursor.getInt(3),
                        cursor.getLong(5), Memory.Phase.valueOf(cursor.getString(4)), cursor.getInt(6) != 0,
                        SyncStore.meta(database,"rev/"+word.key+"/"+cursor.getString(2)));
                if (card.type.isListening() && !RecordingStore.canListen(context, word.key)) continue;
                if (skipped.contains(card.id())) continue;
                if (card.dueAt > now.millis()) {
                    if (nextShortAt == 0 || card.dueAt < nextShortAt) nextShortAt = card.dueAt;
                } else {
                    dueCount++;
                    if (card.shortTerm() && cappedShortWords.contains(word.key)) {
                        shortBlocked++;
                    } else {
                        reviews.add(card);
                    }
                }
            }
        }
        int slots = extra ? reviews.size() : Math.min(reviews.size(),
                Math.max(0, reviewGoal(context) - completedDue(database, now.day())));
        int overLimit = reviews.size() - slots;
        List<Card> fresh = new ArrayList<>();
        int ratio = mix(context);
        int remaining = ratio == 0 || extra ? 0 : Math.max(0, goal - learnedToday);
        int bookLearned = 0;
        for (WordQuery word : words) {
            if (learned.contains(word.key)) {
                bookLearned++;
            } else if (fresh.size() < remaining) {
                Card card = new Card(word, true, LearningEvent.Type.RECALL, -1, 0,
                        Memory.Phase.LEARNING, false);
                if (!skipped.contains(card.id())) fresh.add(card);
            }
        }
        List<Card> queue = new ArrayList<>(slots + fresh.size());
        int nextNew = 0;
        int nextReview = 0;
        int streak = reviewStreak;
        while (nextReview < slots || nextNew < fresh.size()) {
            if (nextNew < fresh.size() && (streak >= ratio || nextReview == slots)) {
                queue.add(fresh.get(nextNew++));
                streak = 0;
            } else {
                queue.add(reviews.get(nextReview++));
                streak++;
            }
        }
        return new Day(now.date(), words.size(), bookLearned, learnedToday, dueCount,
                fresh.size(), overLimit, shortBlocked, nextShortAt, queue);
    }

    private static int completedDue(SQLiteDatabase database, String day) {
        return (int) DatabaseUtils.longForQuery(database,
                """
                SELECT COUNT(DISTINCT COALESCE(e.task_id,e.id)) FROM learning_events e
                WHERE e.day=? AND e.formal=1 AND (e.task_id IS NULL OR NOT EXISTS (
                    SELECT 1 FROM learning_events previous WHERE previous.formal=1
                        AND previous.task_id=e.task_id AND previous.day<e.day))
                """,
                new String[]{day});
    }

    static void results(Context context, List<Card> cards, Consumer<Map<String, Answer>> onResult) {
        WordHistory.execute(context, database -> {
            Map<String, Answer> results = new HashMap<>();
            for (Card card : cards) {
                Answer answer = readTaskAnswer(database, card.id());
                if (answer != null) results.put(card.id(), answer);
            }
            return results;
        }, onResult);
    }

    static void result(Context context, String id, Consumer<Answer> onResult) {
        WordHistory.execute(context, database -> {
            Answer answer=readAnswer(database,id);
            return answer==null?readTaskAnswer(database,id):answer;
        }, onResult);
    }

    static void submit(Context context, Card task, boolean extra, Attempt attempt,
            Consumer<Answer> onResult) {
        Context app = context.getApplicationContext();
        WordHistory.execute(app, database -> {
            SyncStore.requireWritable();
            database.beginTransaction();
            try {
                Answer result = settle(database, app, task, extra, attempt);
                database.setTransactionSuccessful();
                return result;
            } finally {
                database.endTransaction();
            }
        }, answer -> {
            onResult.accept(answer);
            if (answer != null && answer.result != null) WordHistory.notifyChanged();
        });
    }

    static Answer settle(SQLiteDatabase database, Context context, Card task, boolean extra,
            Attempt attempt) {
        Answer saved = readAnswer(database, attempt.id);
        if (saved != null) return saved;
        LearningEvent.Time time = LearningEvent.Time.now();
        if (task != null && !stillAvailable(database, context, task, extra, time)) {
            return Answer.OBSOLETE;
        }
        boolean formal = task != null && task.revision >= 0;
        String predecessor=SyncStore.meta(database,"rev/"+attempt.word.key+"/"+attempt.type.name());
        org.json.JSONArray enabled=new org.json.JSONArray();
        if (!LearningEvent.record(database, attempt.id, attempt.word, attempt.source, attempt.type,
                attempt.result, time, attempt.hints, attempt.plays, attempt.independent, formal)) {
            throw new SQLiteException("Attempt could not be recorded: " + attempt.id);
        }
        WordHistory.recordLearning(database, attempt.word, attempt.source, time);
        long nextDue = 0;
        Memory.Phase phase = null;
        if (task != null || attempt.independent) {
            Memory.Model model = Memory.grade(database, context, attempt.word.key, attempt.type, attempt.result, time);
            nextDue = model.card().getDue().toEpochMilli();
            phase = model.phase();
            if (attempt.type == LearningEvent.Type.RECALL && attempt.independent
                    && attempt.result == LearningEvent.Result.RIGHT && !phase.shortTerm()) {
                if (attempt.hasMeaning) {
                    Memory.ensure(database, attempt.word.key, LearningEvent.Type.SPELL,
                            time.millis() + Duration.ofDays(1).toMillis());
                    enabled.put(SyncJson.make("ability","SPELL","delay",Duration.ofDays(1).toMillis()));
                }
                if (Examples.find(attempt.word.key) != null) {
                    Memory.ensure(database, attempt.word.key, LearningEvent.Type.CLOZE,
                            time.millis() + Duration.ofDays(2).toMillis());
                    enabled.put(SyncJson.make("ability","CLOZE","delay",Duration.ofDays(2).toMillis()));
                }
            } else if (attempt.type == LearningEvent.Type.SPELL && attempt.independent
                    && attempt.result == LearningEvent.Result.RIGHT
                    && RecordingStore.canListen(context, attempt.word.key)) {
                Memory.ensure(database, attempt.word.key, LearningEvent.Type.LISTEN_SPELL,
                        time.millis() + Duration.ofDays(1).toMillis());
                enabled.put(SyncJson.make("ability","LISTEN_SPELL","delay",Duration.ofDays(1).toMillis()));
                if (attempt.hasMeaning) {
                    Memory.ensure(database, attempt.word.key, LearningEvent.Type.LISTEN_MEANING,
                            time.millis() + Duration.ofDays(2).toMillis());
                    enabled.put(SyncJson.make("ability","LISTEN_MEANING","delay",Duration.ofDays(2).toMillis()));
                }
            }
        } else if (attempt.result != LearningEvent.Result.RIGHT) {
            nextDue = time.millis() + Memory.TEN_MINUTES;
            Memory.supplement(database, attempt.word.key, attempt.type, nextDue);
            phase = Memory.Phase.RELEARNING;
        }
        database.execSQL("""
                UPDATE learning_events SET next_due = ?, next_phase = ?, response = ?, audio_history = ? WHERE id = ?
                """, new Object[]{nextDue, phase == null ? null : phase.name(), attempt.response,
                attempt.audioHistory, attempt.id});
        org.json.JSONObject replay=SyncJson.make("model",Memory.MODEL,"rules",1,"retention",retention(context),
                "rating",Memory.rating(attempt.result).name(),"schedule",task!=null||attempt.independent,
                "pred",predecessor,"revision",task==null?-1:task.revision,"enable",enabled);
        database.execSQL("UPDATE learning_events SET task_id=?,replay=? WHERE id=?",new Object[]{task==null?null:task.id(),SyncJson.canonical(replay),attempt.id});
        SyncStore.event(database,attempt.id,replay);
        if(task!=null||attempt.independent)SyncStore.putMeta(database,"rev/"+attempt.word.key+"/"+attempt.type.name(),attempt.id);
        return new Answer(attempt.result, nextDue, phase, attempt.response, attempt.audioHistory);
    }

    private static boolean stillAvailable(SQLiteDatabase database, Context context, Card card, boolean extra,
            LearningEvent.Time time) {
        if (card.revision < 0) {
            String[] key = {card.word.key};
            long exists = DatabaseUtils.longForQuery(database,
                    "SELECT COUNT(*) FROM learning_words WHERE word_key = ?", key);
            long total = DatabaseUtils.longForQuery(database,
                    "SELECT COUNT(*) FROM learning_words WHERE first_day = ?",
                    new String[]{Long.toString(time.date().toEpochDay())});
            return exists == 0 && total < goal(context) && mix(context) > 0;
        }
        if (!extra && completedDue(database, time.day()) >= reviewGoal(context)) return false;
        if(!card.stateVersion.isEmpty()&&!card.stateVersion.equals(SyncStore.meta(database,"rev/"+card.word.key+"/"+card.type.name())))return false;
        try (Cursor cursor = database.rawQuery("""
                SELECT reviews, MIN(due_at, COALESCE(practice_at, due_at))
                FROM memory_states WHERE word_key = ? AND ability = ?
                """, new String[]{card.word.key, card.type.name()})) {
            return cursor.moveToFirst() && cursor.getInt(0) == card.revision
                    && cursor.getLong(1) == card.dueAt && card.dueAt <= time.millis();
        }
    }

    private static Answer readAnswer(SQLiteDatabase database, String id) {
        try (Cursor cursor = database.rawQuery("""
                SELECT result, next_due, next_phase, response, audio_history FROM learning_events
                WHERE id = ? AND result IS NOT NULL
                """, new String[]{id})) {
            if (!cursor.moveToFirst()) return null;
            return new Answer(LearningEvent.Result.valueOf(cursor.getString(0)), cursor.getLong(1),
                    cursor.isNull(2) ? null : Memory.Phase.valueOf(cursor.getString(2)), cursor.getString(3),
                    cursor.getString(4));
        }
    }

    private static Answer readTaskAnswer(SQLiteDatabase database,String task) {
        try(Cursor c=database.rawQuery("SELECT id FROM learning_events WHERE task_id=? OR id=? ORDER BY occurred_at,id LIMIT 1",new String[]{task,task})) {
            return c.moveToFirst()?readAnswer(database,c.getString(0)):null;
        }
    }

    record Attempt(String id, WordQuery word, LearningEvent.Source source, LearningEvent.Type type,
                   LearningEvent.Result result, int hints, int plays, boolean independent,
                   String response, boolean hasMeaning, String audioHistory) {
        Attempt(String id, WordQuery word, LearningEvent.Source source, LearningEvent.Type type,
                LearningEvent.Result result, int hints, int plays, boolean independent,
                String response, boolean hasMeaning) {
            this(id, word, source, type, result, hints, plays, independent, response, hasMeaning, null);
        }
    }

    record Card(WordQuery word, boolean isNew, LearningEvent.Type type, int revision, long dueAt,
                Memory.Phase phase, boolean supplement, String stateVersion) {
        Card(WordQuery word,boolean isNew,LearningEvent.Type type,int revision,long dueAt,Memory.Phase phase,boolean supplement) {
            this(word,isNew,type,revision,dueAt,phase,supplement,"");
        }
        String id() {
            return revision < 0 ? "new/" + word.key
                    : "task/" + type.name() + "/" + revision + "/" + dueAt + "/" + word.key
                        +(stateVersion.isEmpty()?"":"/"+SyncJson.hash(stateVersion).substring(0,16));
        }

        boolean shortTerm() {
            return phase.shortTerm() || supplement;
        }

        String encode() {
            return String.join("\n", word.display, Boolean.toString(isNew), type.name(),
                    Integer.toString(revision), Long.toString(dueAt), phase.name(), Boolean.toString(supplement),stateVersion);
        }

        static Card decode(String value) {
            String[] items = value.split("\n", -1);
            return new Card(WordQuery.from(items[0]), Boolean.parseBoolean(items[1]),
                    LearningEvent.Type.valueOf(items[2]), Integer.parseInt(items[3]), Long.parseLong(items[4]),
                    Memory.Phase.valueOf(items[5]), Boolean.parseBoolean(items[6]),items.length>7?items[7]:"");
        }
    }

    record Day(LocalDate date, int bookSize, int bookLearned, int learnedToday, int dueCount,
               int newCount, int overLimit, int shortBlocked, long nextShortAt, List<Card> queue) {}

    record Answer(LearningEvent.Result result, long nextDue, Memory.Phase phase, String response, String audioHistory) {
        static final Answer OBSOLETE = new Answer(null, 0, null, null, null);
    }
}
