package cn.wordedge.app;

import android.app.Activity;
import android.app.Instrumentation;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.os.Bundle;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

public final class StorageChecks extends Instrumentation {
    private boolean benchmark;
    private static final LocalDate FIRST = LocalDate.parse("2026-03-01");
    private static final LocalDate LAST = FIRST.plusDays(2);
    private static final LocalDate DUE = LAST.plusDays(14);

    @Override
    public void onCreate(Bundle args) {
        super.onCreate(args);
        benchmark = args == null || !"false".equals(args.getString("benchmark"));
        start();
    }

    @Override
    public void onStart() {
        Bundle report = new Bundle();
        try {
            for (int version = 1; version <= 3; version++) {
                checkUpgrade(version);
            }
            checkIdempotence();
            checkLongTerm();
            checkShortTasks();
            RecordingChecks.run(getTargetContext());
            String syncReport=SyncChecks.run(benchmark);
            report.putString("stream", "\nStorage and recording checks passed.\n"+syncReport+"\n");
            finish(Activity.RESULT_OK, report);
        } catch (Exception | AssertionError error) {
            report.putString("stream", "\nStorage check failed: " + error + "\n");
            finish(Activity.RESULT_CANCELED, report);
        }
    }

    private void checkUpgrade(int version) {
        try (SQLiteDatabase database = SQLiteDatabase.create(null)) {
            createLegacy(database, version);
            upgrade(database, version);
            equal(7, number(database, "SELECT lookup_count FROM word_history WHERE word_key='retain'"));
            equal(1234, number(database, "SELECT saved_at FROM word_history WHERE word_key='retain'"));
            equal(3, number(database, "SELECT COUNT(*) FROM study_days"));
            equal(3, number(database, "SELECT COUNT(*) FROM spelling_history"));
            equal(0, number(database, "SELECT COUNT(*) FROM learning_events"));
            if (version == 1) {
                equal(3, number(database, "SELECT COUNT(*) FROM spelling_history WHERE kind=0"));
                equal(0, number(database, "SELECT COUNT(*) FROM memory_states"));
            } else {
                equal(1, number(database, "SELECT COUNT(*) FROM spelling_history WHERE kind=1"));
                equal(1, number(database, "SELECT COUNT(*) FROM spelling_history WHERE kind=2"));
                equal(1, number(database, "SELECT COUNT(*) FROM spelling_history WHERE kind=0"));
                equal(DUE.toEpochDay(), number(database, "SELECT due_day FROM learning_words"));
                equal(DUE.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli(),
                        number(database, "SELECT due_at FROM memory_states"));
                equal(1, number(database, "SELECT estimated FROM memory_states"));
            }
        }
    }

    private void checkIdempotence() {
        try (SQLiteDatabase database = SQLiteDatabase.create(null)) {
            createLegacy(database, 1);
            upgrade(database, 1);
            WordQuery word = WordQuery.from("Resilient");
            WordQuery same = WordQuery.from("(RESILIENT)");
            if (!word.key.equals(same.key)) throw new AssertionError("Normalization disagrees");
            ZoneId zone = ZoneId.systemDefault();
            Instant instant = FIRST.atStartOfDay(zone).plusHours(12).toInstant();
            LearningEvent.Time time = new LearningEvent.Time(instant.toEpochMilli(), FIRST, zone.getId());
            if (!LearningEvent.record(database, "request", word, LearningEvent.Source.MANUAL,
                    LearningEvent.Type.JOIN, null, time, 0, 0, false, false)) {
                throw new AssertionError("First request was rejected");
            }
            if (LearningEvent.record(database, "request", same, LearningEvent.Source.MANUAL,
                    LearningEvent.Type.JOIN, null, time, 0, 0, false, false)) {
                throw new AssertionError("Duplicate request was accepted");
            }
            WordHistory.recordLearning(database, word, LearningEvent.Source.MANUAL, time);
            WordHistory.recordLearning(database, same, LearningEvent.Source.SCREEN, time);
            LearningEvent.Time next = new LearningEvent.Time(instant.plusSeconds(86400).toEpochMilli(),
                    FIRST.plusDays(1), zone.getId());
            WordHistory.recordLearning(database, same, LearningEvent.Source.SCREEN, next);
            equal(2, number(database, "SELECT COUNT(*) FROM study_days WHERE word_key='resilient'"));
            equal(1, number(database, "SELECT COUNT(*) FROM spelling_history WHERE word_key='resilient' AND kind=1"));
            equal(1, number(database, "SELECT COUNT(*) FROM spelling_history WHERE word_key='resilient' AND kind=2"));
            equal(FIRST.toEpochDay(), number(database, "SELECT first_day FROM learning_words WHERE word_key='resilient'"));

            StudyPlan.Attempt attempt = new StudyPlan.Attempt("spelling-attempt", same, LearningEvent.Source.DATE,
                    LearningEvent.Type.SPELL, LearningEvent.Result.RIGHT, 0, 0, true, "RESILIENT", false);
            StudyPlan.Answer first = StudyPlan.settle(database, getTargetContext(), null, false, attempt);
            StudyPlan.Answer replay = StudyPlan.settle(database, getTargetContext(), null, false, attempt);
            if (!first.equals(replay)) throw new AssertionError("Replay changed the result");
            equal(1, number(database, "SELECT COUNT(*) FROM learning_events WHERE id='spelling-attempt'"));
            equal(1, number(database, "SELECT reviews FROM memory_states WHERE word_key='resilient' AND ability='SPELL'"));

            WordQuery retry = WordQuery.from("orchard");
            database.beginTransaction();
            try {
                LearningEvent.record(database, "retry", retry, LearningEvent.Source.MANUAL,
                        LearningEvent.Type.JOIN, null, time, 0, 0, false, false);
                WordHistory.recordLearning(database, retry, LearningEvent.Source.MANUAL, time);
            } finally {
                database.endTransaction();
            }
            equal(0, number(database, "SELECT COUNT(*) FROM learning_words WHERE word_key='orchard'"));
            equal(0, number(database, "SELECT COUNT(*) FROM memory_states WHERE word_key='orchard'"));
            equal(0, number(database, "SELECT COUNT(*) FROM spelling_history WHERE word_key='orchard'"));
            if (!LearningEvent.record(database, "retry", retry, LearningEvent.Source.MANUAL,
                    LearningEvent.Type.JOIN, null, time, 0, 0, false, false)) {
                throw new AssertionError("Rolled back request could not be retried");
            }
            WordHistory.recordLearning(database, retry, LearningEvent.Source.MANUAL, time);
            equal(1, number(database, "SELECT COUNT(*) FROM learning_events WHERE id='retry'"));
            equal(1, number(database, "SELECT COUNT(*) FROM spelling_history WHERE word_key='orchard'"));
        }
    }

    private void checkLongTerm() {
        try (SQLiteDatabase database = SQLiteDatabase.create(null)) {
            createLegacy(database, 3);
            upgrade(database, 3);
            database.execSQL("UPDATE memory_states SET stability=600, difficulty=4.0 WHERE word_key='retain'");
            WordQuery word = WordQuery.from("retain");
            ZoneId zone = ZoneId.systemDefault();
            LearningEvent.Time last = null;
            for (int step = 0; step < 3; step++) {
                LocalDate date = DUE.plusDays(step * 10L);
                long timestamp = date.atStartOfDay(zone).toInstant().toEpochMilli();
                last = new LearningEvent.Time(timestamp, date, zone.getId());
                LearningEvent.record(database, "success-" + step, word, LearningEvent.Source.BOOK,
                        LearningEvent.Type.RECALL, LearningEvent.Result.RIGHT, last, 0, 0, true, true);
            }
            Memory.Model strong = Memory.grade(database, getTargetContext(), word.key, LearningEvent.Type.RECALL,
                    LearningEvent.Result.RIGHT, last);
            if (strong.phase() != Memory.Phase.LONG_TERM) throw new AssertionError("Expected long-term recall");
            Instant due = strong.card().getDue();
            LearningEvent.Time forgottenAt = new LearningEvent.Time(due.toEpochMilli(),
                    due.atZone(zone).toLocalDate(), zone.getId());
            Memory.Model lapsed = Memory.grade(database, getTargetContext(), word.key, LearningEvent.Type.RECALL,
                    LearningEvent.Result.WRONG, forgottenAt);
            if (lapsed.phase() != Memory.Phase.RELEARNING) throw new AssertionError("Expected relearning after lapse");
            equal(strong.lapses() + 1, lapsed.lapses());
        }
    }

    private void checkShortTasks() {
        try (SQLiteDatabase database = SQLiteDatabase.create(null)) {
            createLegacy(database, 1);
            upgrade(database, 1);
            WordQuery word = WordQuery.from("sustain");
            LearningEvent.Time time = LearningEvent.Time.now();
            LearningEvent.Type type = LearningEvent.Type.RECALL;
            WordHistory.recordLearning(database, word, LearningEvent.Source.MANUAL, time);
            StudyPlan.Card initial = new StudyPlan.Card(word, true, type, 0, time.millis(),
                    Memory.Phase.LEARNING, false);
            StudyPlan.Attempt failure = new StudyPlan.Attempt(initial.id(), word, LearningEvent.Source.BOOK,
                    type, LearningEvent.Result.WRONG, 0, 0, true, null, true);
            StudyPlan.Answer first = StudyPlan.settle(database, getTargetContext(), initial, true, failure);
            if (!first.equals(StudyPlan.settle(database, getTargetContext(), initial, true, failure))) {
                throw new AssertionError("Replayed task was graded again");
            }
            equal(1, number(database, "SELECT COUNT(*) FROM learning_events WHERE formal=1"));
            StudyPlan.Card early = new StudyPlan.Card(word, true, type, 1, first.nextDue(),
                    Memory.Phase.LEARNING, false);
            StudyPlan.Attempt success = new StudyPlan.Attempt(early.id(), word, LearningEvent.Source.BOOK,
                    type, LearningEvent.Result.RIGHT, 0, 0, true, null, true);
            if (StudyPlan.settle(database, getTargetContext(), early, true, success).result() != null) {
                throw new AssertionError("Future task was accepted before its due time");
            }
            long ready = time.millis() - 1000;
            database.execSQL("UPDATE memory_states SET due_at=? WHERE word_key='sustain'", new Object[]{ready});
            StudyPlan.Card repeat = new StudyPlan.Card(word, true, type, 1, ready, Memory.Phase.LEARNING, false);
            StudyPlan.Attempt later = new StudyPlan.Attempt(repeat.id(), word, LearningEvent.Source.BOOK,
                    type, LearningEvent.Result.RIGHT, 0, 0, true, null, true);
            if (StudyPlan.settle(database, getTargetContext(), repeat, true, later).result() != LearningEvent.Result.RIGHT) {
                throw new AssertionError("Due task could not be reviewed");
            }
            equal(2, number(database, "SELECT COUNT(*) FROM learning_events WHERE formal=1"));
            equal(1, number(database, "SELECT COUNT(*) FROM spelling_history WHERE word_key='sustain' AND kind=1"));
        }
    }

    private static void upgrade(SQLiteDatabase database, int version) {
        database.beginTransaction();
        try {
            WordHistory.upgradeSchema(database, version);
            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
    }

    static void createLegacy(SQLiteDatabase database, int version) {
        database.execSQL("""
                CREATE TABLE word_history (
                    word_key TEXT PRIMARY KEY NOT NULL, display_word TEXT NOT NULL,
                    lookup_count INTEGER NOT NULL DEFAULT 0, last_lookup INTEGER NOT NULL DEFAULT 0,
                    saved_at INTEGER NOT NULL DEFAULT 0
                )
                """);
        database.execSQL("""
                CREATE TABLE study_days (
                    day TEXT NOT NULL, word_key TEXT NOT NULL, PRIMARY KEY(day, word_key)
                ) WITHOUT ROWID
                """);
        database.execSQL("INSERT INTO word_history VALUES ('retain','retain',7,1233,1234)");
        for (LocalDate day : new LocalDate[]{FIRST, FIRST.plusDays(1), LAST}) {
            WordHistory.recordDay(database, day.toString(), "retain");
        }
        if (version >= 2) {
            StudyPlan.createSchema(database);
            database.execSQL("INSERT INTO learning_words VALUES ('retain','retain',?,?,3,0)",
                    new Object[]{FIRST.toEpochDay(), DUE.toEpochDay()});
        }
        if (version == 3) {
            SpellingHistory.createSchema(database);
            database.execSQL("""
                    INSERT INTO spelling_history VALUES
                        (?, 'retain', 1), (?, 'retain', 0), (?, 'retain', 2)
                    """, new Object[]{FIRST.toString(), FIRST.plusDays(1).toString(), LAST.toString()});
        }
    }

    private static long number(SQLiteDatabase database, String sql) {
        return DatabaseUtils.longForQuery(database, sql, null);
    }

    private static void equal(long expected, long actual) {
        if (expected != actual) throw new AssertionError("Expected " + expected + ", observed " + actual);
    }
}
