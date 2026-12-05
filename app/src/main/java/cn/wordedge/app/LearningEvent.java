package cn.wordedge.app;

import android.content.ContentValues;
import android.database.sqlite.SQLiteDatabase;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

final class LearningEvent {
    enum Source {
        MANUAL(R.string.entry_manual), SCREEN(R.string.entry_screen), SAMPLE(R.string.entry_sample),
        FAVORITES(R.string.wordbook_saved), BOOK(R.string.entry_book), DATE(R.string.entry_date),
        CARD(R.string.entry_card), LEGACY(R.string.spelling_legacy);

        final int label;

        Source(int label) {
            this.label = label;
        }
    }

    enum Type {
        LOOKUP(R.string.lookup_title), JOIN(R.string.entry_join), RECALL(R.string.study_title),
        SPELL(R.string.spelling_title), LISTEN_MEANING(R.string.listen_meaning),
        LISTEN_SPELL(R.string.listen_spell), CLOZE(R.string.cloze_title);

        final int label;

        Type(int label) {
            this.label = label;
        }

        boolean isListening() {
            return this == LISTEN_MEANING || this == LISTEN_SPELL;
        }
    }

    enum Result {
        RIGHT(R.string.study_result_right), HARD(R.string.study_uncertain),
        WRONG(R.string.study_unknown), HINTED(R.string.study_recalled),
        REVEALED(R.string.study_recalled_reveal);

        final int label;

        Result(int label) {
            this.label = label;
        }
    }

    record Time(long millis, LocalDate date, String zone) {
        static Time now() {
            Instant instant = Instant.now();
            ZoneId zone = ZoneId.systemDefault();
            return new Time(instant.toEpochMilli(), instant.atZone(zone).toLocalDate(), zone.getId());
        }

        String day() {
            return date.toString();
        }
    }

    private LearningEvent() {}

    static String requestId() {
        return UUID.randomUUID().toString();
    }

    static void createSchema(SQLiteDatabase database) {
        database.execSQL("""
                CREATE TABLE learning_events (
                    id TEXT PRIMARY KEY NOT NULL,
                    word_key TEXT NOT NULL,
                    source TEXT NOT NULL,
                    type TEXT NOT NULL,
                    result TEXT,
                    occurred_at INTEGER NOT NULL,
                    day TEXT NOT NULL,
                    zone TEXT NOT NULL,
                    hints INTEGER NOT NULL,
                    plays INTEGER NOT NULL,
                    independent INTEGER NOT NULL,
                    formal INTEGER NOT NULL
                ) WITHOUT ROWID
                """);
        database.execSQL("CREATE INDEX learning_event_day ON learning_events(day, type, result)");
        database.execSQL("CREATE INDEX learning_event_word ON learning_events(word_key, type, day)");
    }

    static void addAudioSchema(SQLiteDatabase database) {
        database.execSQL("ALTER TABLE learning_events ADD COLUMN audio_history TEXT");
    }

    static boolean record(SQLiteDatabase database, String id, WordQuery query, Source source,
            Type type, Result result, Time time, int hints, int plays, boolean independent,
            boolean formal) {
        ContentValues row = new ContentValues();
        row.put("id", id);
        row.put("word_key", query.key);
        row.put("source", source.name());
        row.put("type", type.name());
        if (result != null) {
            row.put("result", result.name());
        }
        row.put("occurred_at", time.millis);
        row.put("day", time.day());
        row.put("zone", time.zone);
        row.put("hints", hints);
        row.put("plays", plays);
        row.put("independent", independent);
        row.put("formal", formal);
        return database.insertWithOnConflict("learning_events", null, row,
                SQLiteDatabase.CONFLICT_IGNORE) != -1;
    }
}
