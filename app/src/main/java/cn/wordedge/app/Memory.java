package cn.wordedge.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;

import io.github.openspacedrepetition.Card;
import io.github.openspacedrepetition.Rating;
import io.github.openspacedrepetition.Scheduler;
import io.github.openspacedrepetition.State;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

final class Memory {
    static final String MODEL = "FSRS-6/java-fsrs-1.0.0/default";
    static final long TEN_MINUTES = Duration.ofMinutes(10).toMillis();
    private static final long DAY_MILLIS = Duration.ofDays(1).toMillis();

    enum Phase {
        LEARNING(R.string.memory_learning), REVIEW(R.string.study_card_review),
        RELEARNING(R.string.memory_relearning), LONG_TERM(R.string.memory_long_term);

        final int label;

        Phase(int label) {
            this.label = label;
        }

        boolean shortTerm() {
            return this == LEARNING || this == RELEARNING;
        }
    }

    record Model(Card card, int reviews, int lapses, boolean mastered, boolean estimated) {
        Phase phase() {
            return mastered ? Phase.LONG_TERM : Phase.valueOf(card.getState().name());
        }
    }

    private Memory() {}

    static String timeLabel(long millis) {
        return DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                .format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()));
    }

    static void install(SQLiteDatabase database) {
        database.execSQL("""
                CREATE TABLE memory_states (
                    word_key TEXT NOT NULL,
                    ability TEXT NOT NULL,
                    phase TEXT NOT NULL,
                    step INTEGER,
                    difficulty REAL,
                    stability REAL,
                    reviewed_at INTEGER,
                    due_at INTEGER NOT NULL,
                    practice_at INTEGER,
                    reviews INTEGER NOT NULL,
                    lapses INTEGER NOT NULL,
                    estimated INTEGER NOT NULL,
                    model TEXT NOT NULL,
                    PRIMARY KEY (word_key, ability)
                ) WITHOUT ROWID
                """);
        database.execSQL("CREATE INDEX memory_due ON memory_states(due_at)");
        database.execSQL("CREATE INDEX memory_practice ON memory_states(practice_at)");
        database.execSQL("ALTER TABLE learning_events ADD COLUMN next_due INTEGER NOT NULL DEFAULT 0");
        database.execSQL("ALTER TABLE learning_events ADD COLUMN next_phase TEXT");
        database.execSQL("ALTER TABLE learning_events ADD COLUMN response TEXT");
        ZoneId zone = ZoneId.systemDefault();
        try (Cursor cursor = database.rawQuery("""
                SELECT w.word_key, w.due_day, w.level, w.last_feedback,
                    (SELECT MIN(e.occurred_at) FROM learning_events e
                     WHERE e.word_key = w.word_key AND e.type = 'JOIN'),
                    EXISTS(SELECT 1 FROM learning_events e
                           WHERE e.word_key = w.word_key AND e.type = 'RECALL')
                FROM learning_words w
                """, null)) {
            while (cursor.moveToNext()) {
                String key = cursor.getString(0);
                int level = cursor.getInt(2);
                int feedback = cursor.getInt(3);
                if (!cursor.isNull(4) && cursor.getInt(5) == 0) {
                    ensure(database, key, LearningEvent.Type.RECALL, cursor.getLong(4));
                    continue;
                }
                int interval = feedback == 0 ? legacyInterval(level) : feedback == 1 ? 2 : 1;
                LocalDate due = LocalDate.ofEpochDay(cursor.getLong(1));
                State state = feedback == 2 ? State.RELEARNING : State.REVIEW;
                Card estimate = Card.builder().cardId(key.hashCode()).state(state)
                        .step(state == State.RELEARNING ? 0 : null)
                        .due(due.atStartOfDay(zone).toInstant())
                        .lastReview(due.minusDays(interval).atStartOfDay(zone).toInstant())
                        .stability((double) interval)
                        .difficulty(feedback == 2 ? 8.0 : 7.5 - Math.min(level, 5) * 0.5)
                        .build();
                save(database, key, LearningEvent.Type.RECALL,
                        new Model(estimate, Math.max(1, level), 0, false, true));
            }
        }
    }

    private static int legacyInterval(int level) {
        return switch (level) {
            case 2 -> 7;
            case 3 -> 14;
            case 4 -> 30;
            case 5 -> 60;
            default -> 3;
        };
    }

    static void ensure(SQLiteDatabase database, String key, LearningEvent.Type type, long dueAt) {
        database.execSQL("""
                INSERT OR IGNORE INTO memory_states
                    (word_key, ability, phase, step, due_at, reviews, lapses, estimated, model)
                VALUES (?, ?, 'LEARNING', 0, ?, 0, 0, 0, ?)
                """, new Object[]{key, type.name(), dueAt, MODEL});
    }

    static Model read(SQLiteDatabase database, String key, LearningEvent.Type type) {
        try (Cursor cursor = database.rawQuery("""
                SELECT phase, step, difficulty, stability, reviewed_at, due_at, reviews, lapses, estimated
                FROM memory_states WHERE word_key = ? AND ability = ?
                """, new String[]{key, type.name()})) {
            if (!cursor.moveToFirst()) return null;
            Phase phase = Phase.valueOf(cursor.getString(0));
            Card card = Card.builder().cardId(key.hashCode())
                    .state(phase == Phase.LONG_TERM ? State.REVIEW : State.valueOf(phase.name()))
                    .step(cursor.isNull(1) ? null : cursor.getInt(1))
                    .difficulty(cursor.isNull(2) ? null : cursor.getDouble(2))
                    .stability(cursor.isNull(3) ? null : cursor.getDouble(3))
                    .lastReview(cursor.isNull(4) ? null : Instant.ofEpochMilli(cursor.getLong(4)))
                    .due(Instant.ofEpochMilli(cursor.getLong(5))).build();
            return new Model(card, cursor.getInt(6), cursor.getInt(7),
                    phase == Phase.LONG_TERM, cursor.getInt(8) != 0);
        }
    }

    static Rating rating(LearningEvent.Result result) {
        return switch (result) {
            case RIGHT -> Rating.GOOD;
            case HARD -> Rating.HARD;
            case WRONG, HINTED, REVEALED -> Rating.AGAIN;
        };
    }

    static Scheduler scheduler(int retention) {
        return Scheduler.builder().desiredRetention(retention / 100.0).enableFuzzing(false).build();
    }

    static Model grade(SQLiteDatabase database, Context context, String key, LearningEvent.Type type,
            LearningEvent.Result result, LearningEvent.Time time) {
        return grade(database,key,type,result,time,StudyPlan.retention(context),(int)DatabaseUtils.longForQuery(database,"""
                    SELECT COUNT(DISTINCT day) FROM learning_events
                    WHERE word_key = ? AND type = ? AND independent = 1 AND result = 'RIGHT'
                    """,new String[]{key,type.name()}));
    }

    static Model grade(SQLiteDatabase database, String key, LearningEvent.Type type,
            LearningEvent.Result result, LearningEvent.Time time, int retention, int successfulDays) {
        ensure(database, key, type, time.millis());
        Model previous = read(database, key, type);
        Instant now = Instant.ofEpochMilli(time.millis());
        Instant last = previous.card.getLastReview();
        Instant reviewedAt = last != null && last.isAfter(now) ? last : now;
        Rating rating = rating(result);
        Card updated = scheduler(retention)
                .reviewCard(previous.card, rating, reviewedAt).card();
        int lapses = previous.lapses
                + (previous.card.getState() == State.REVIEW && rating == Rating.AGAIN ? 1 : 0);
        boolean mastered = updated.getState() == State.REVIEW
                && updated.getDue().toEpochMilli() - reviewedAt.toEpochMilli() >= 30 * DAY_MILLIS
                && successfulDays >= 3;
        Model next = new Model(updated, previous.reviews + 1, lapses, mastered, previous.estimated);
        save(database, key, type, next);
        return next;
    }

    static void supplement(SQLiteDatabase database, String key, LearningEvent.Type type, long at) {
        ensure(database, key, type, at);
        database.execSQL("""
                UPDATE memory_states
                SET practice_at = CASE WHEN practice_at IS NULL OR practice_at > ? THEN ? ELSE practice_at END
                WHERE word_key = ? AND ability = ?
                """, new Object[]{at, at, key, type.name()});
    }

    private static void save(SQLiteDatabase database, String key, LearningEvent.Type type, Model model) {
        Card card = model.card;
        ContentValues values = new ContentValues();
        values.put("word_key", key);
        values.put("ability", type.name());
        values.put("phase", model.phase().name());
        values.put("step", card.getStep());
        values.put("difficulty", card.getDifficulty());
        values.put("stability", card.getStability());
        values.put("reviewed_at", card.getLastReview() == null ? null : card.getLastReview().toEpochMilli());
        values.put("due_at", card.getDue().toEpochMilli());
        values.put("reviews", model.reviews);
        values.put("lapses", model.lapses);
        values.put("estimated", model.estimated);
        values.put("model", MODEL);
        database.insertWithOnConflict("memory_states", null, values, SQLiteDatabase.CONFLICT_REPLACE);
    }
}
