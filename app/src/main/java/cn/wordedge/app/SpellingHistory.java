package cn.wordedge.app;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

final class SpellingHistory {
    static final int ALL = -1;
    static final int LEGACY = 0;
    static final int NEW = 1;
    static final int REVIEW = 2;

    private SpellingHistory() {}

    static void createSchema(SQLiteDatabase database) {
        database.execSQL("""
                CREATE TABLE spelling_history (
                    day TEXT NOT NULL,
                    word_key TEXT NOT NULL,
                    kind INTEGER NOT NULL CHECK (kind IN (0, 1, 2)),
                    PRIMARY KEY (day, word_key)
                ) WITHOUT ROWID
                """);
    }

    static void restoreLegacy(SQLiteDatabase database) {
        // Version 2 saved the first day and next due day. Keep its interval rules
        // here so future scheduling changes do not alter the recovered dates.
        database.execSQL("""
                WITH previous AS (
                    SELECT word_key,
                        date(first_day * 86400, 'unixepoch') AS first_date,
                        date((due_day - CASE last_feedback
                            WHEN 0 THEN CASE level
                                WHEN 1 THEN 3 WHEN 2 THEN 7 WHEN 3 THEN 14
                                WHEN 4 THEN 30 WHEN 5 THEN 60
                            END
                            WHEN 1 THEN 2
                            WHEN 2 THEN 1
                        END) * 86400, 'unixepoch') AS last_date
                    FROM learning_words
                )
                INSERT INTO spelling_history (day, word_key, kind)
                SELECT first_date, word_key, 1 FROM previous WHERE first_date IS NOT NULL
                UNION ALL
                SELECT last_date, word_key, 2 FROM previous WHERE last_date > first_date
                UNION ALL
                SELECT s.day, s.word_key, 0 FROM study_days s
                JOIN previous p ON p.word_key = s.word_key
                WHERE s.day > p.first_date AND s.day < p.last_date
                """);
    }

    static void record(SQLiteDatabase database, String day, String key, boolean review) {
        database.execSQL("""
                INSERT INTO spelling_history(day, word_key, kind) VALUES (?, ?, ?)
                ON CONFLICT(day, word_key) DO UPDATE SET kind = excluded.kind
                WHERE spelling_history.kind = 0
                """, new Object[]{day, key, review ? REVIEW : NEW});
    }

    static void listDays(Context context, Consumer<List<Day>> onResult) {
        WordHistory.execute(context, database -> {
            List<Day> days = new ArrayList<>();
            try (Cursor cursor = database.rawQuery("""
                    SELECT day, SUM(kind = 1), SUM(kind = 2), SUM(kind = 0)
                    FROM spelling_history GROUP BY day ORDER BY day DESC
                    """, null)) {
                while (cursor.moveToNext()) {
                    days.add(new Day(cursor.getString(0), cursor.getInt(1),
                            cursor.getInt(2), cursor.getInt(3)));
                }
            }
            return days;
        }, onResult);
    }

    static void listWords(Context context, String date, int kind, Consumer<List<Card>> onResult) {
        WordHistory.execute(context, database -> {
            List<Card> words = new ArrayList<>();
            String filter = kind == ALL ? "" : " AND s.kind = ?";
            String[] args = kind == ALL ? new String[]{date} : new String[]{date, Integer.toString(kind)};
            try (Cursor cursor = database.rawQuery("""
                    SELECT COALESCE(l.display_word, w.display_word), s.kind FROM spelling_history s
                    LEFT JOIN learning_words l ON l.word_key = s.word_key
                    LEFT JOIN word_history w ON w.word_key = s.word_key
                    WHERE s.day = ?
                    """ + filter + " ORDER BY s.kind DESC, s.word_key", args)) {
                while (cursor.moveToNext()) {
                    WordQuery word = WordQuery.from(cursor.getString(0));
                    if (word != null) {
                        words.add(new Card(word, cursor.getInt(1)));
                    }
                }
            }
            return words;
        }, onResult);
    }

    static final class Day {
        final String date;
        final int learned;
        final int reviewed;
        final int legacy;

        Day(String date, int learned, int reviewed, int legacy) {
            this.date = date;
            this.learned = learned;
            this.reviewed = reviewed;
            this.legacy = legacy;
        }

        int count(int kind) {
            return switch (kind) {
                case NEW -> learned;
                case REVIEW -> reviewed;
                case LEGACY -> legacy;
                default -> learned + reviewed + legacy;
            };
        }
    }

    static int kindLabel(int kind) {
        return switch (kind) {
            case NEW -> R.string.spelling_new;
            case REVIEW -> R.string.spelling_review;
            default -> R.string.spelling_legacy;
        };
    }

    static final class Card {
        final WordQuery word;
        final int kind;

        Card(WordQuery word, int kind) {
            this.word = word;
            this.kind = kind;
        }
    }
}
