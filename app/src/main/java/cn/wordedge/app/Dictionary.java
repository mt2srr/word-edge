package cn.wordedge.app;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.regex.Pattern;

final class Dictionary {
    private static final String ASSET = "words-v1.db";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final Pattern ACCENTS = Pattern.compile("\\p{M}+");
    private static final String[] DISTRACTORS = {
            "airplane", "umbrella", "lawyer", "spoon", "mirror", "river",
            "orange", "mountain", "hospital", "tomorrow", "paint", "sleep", "paper"
    };

    // Only the dictionary worker accesses this connection.
    private static SQLiteDatabase database;

    private Dictionary() {}

    static void lookup(Context context, WordQuery query, Consumer<Result> onResult) {
        Context app = context.getApplicationContext();
        IO.execute(() -> {
            Result result = find(app, query.key);
            app.getMainExecutor().execute(() -> onResult.accept(result));
        });
    }

    static String testClue(Entry entry, WordQuery word) {
        if (entry == null) return "";
        String clue = entry.translation.trim().isEmpty() ? entry.definition : entry.translation;
        return mask(mask(clue, word.display), entry.word).trim();
    }

    private static String mask(String value, String term) {
        return Pattern.compile("(?iu)(?<!\\p{L})" + Pattern.quote(term) + "(?!\\p{L})")
                .matcher(value).replaceAll("___");
    }

    record Choice(String text, boolean correct) {}

    static void choices(Context context, WordQuery query, Consumer<List<Choice>> onResult) {
        Context app = context.getApplicationContext();
        IO.execute(() -> {
            List<Choice> choices = buildChoices(app, query);
            app.getMainExecutor().execute(() -> onResult.accept(choices));
        });
    }

    private static List<Choice> buildChoices(Context context, WordQuery query) {
        Entry correct = find(context, query.key).entry;
        if (correct == null || correct.translation.trim().isEmpty()) return List.of();
        List<Choice> choices = new ArrayList<>();
        Set<String> used = new HashSet<>();
        addChoice(choices, used, correct, query, true);
        if (choices.isEmpty()) return List.of();
        for (String key : DISTRACTORS) {
            if (choices.size() == 4) break;
            if (!key.equals(correct.key)) {
                addChoice(choices, used, find(context, key).entry, query, false);
            }
        }
        return choices.size() == 4 ? choices : List.of();
    }

    private static void addChoice(List<Choice> choices, Set<String> used, Entry entry,
            WordQuery target, boolean correct) {
        if (entry == null || entry.translation.trim().isEmpty()) return;
        String gloss = mask(mask(entry.translation, target.display), entry.word).trim();
        Set<String> senses = new HashSet<>();
        for (String term : gloss.toLowerCase(Locale.ROOT).split("[,，;；、\\n]+")) {
            String sense = term.replaceAll("^[a-z.\\s]+", "").trim();
            if (sense.codePoints().anyMatch(Character::isLetter)) senses.add(sense);
        }
        if (senses.isEmpty() || senses.stream().anyMatch(used::contains)) return;
        String label = gloss.split("\\n", 2)[0];
        if (label.length() > 72) {
            label = label.substring(0, 72) + "…";
        }
        choices.add(new Choice(label, correct));
        used.addAll(senses);
    }

    private static Result find(Context context, String key) {
        try {
            SQLiteDatabase db = open(context);
            Entry entry = read(db, key);
            if (entry == null) {
                try (Cursor alias = db.rawQuery("SELECT base FROM aliases WHERE key = ?",
                        new String[]{key})) {
                    if (alias.moveToFirst()) {
                        entry = read(db, alias.getString(0));
                    }
                }
            }
            if (entry == null && key.endsWith("'s")) {
                entry = read(db, key.substring(0, key.length() - 2));
            }
            if (entry == null) {
                String plain = ACCENTS.matcher(Normalizer.normalize(key, Normalizer.Form.NFD))
                        .replaceAll("");
                if (!plain.equals(key)) {
                    entry = read(db, plain);
                }
            }
            return new Result(entry, false);
        } catch (IOException | SQLiteException ignored) {
            return new Result(null, true);
        }
    }

    private static Entry read(SQLiteDatabase db, String key) {
        try (Cursor cursor = db.rawQuery(
                "SELECT key, word, phonetic, translation, definition FROM words WHERE key = ?",
                new String[]{key})) {
            return cursor.moveToFirst() ? new Entry(cursor.getString(0), cursor.getString(1),
                    cursor.getString(2), cursor.getString(3), cursor.getString(4)) : null;
        }
    }

    private static SQLiteDatabase open(Context context) throws IOException {
        if (database != null) {
            return database;
        }
        File directory = context.getNoBackupFilesDir();
        File target = new File(directory, ASSET);
        if (!target.isFile()) {
            File pending = new File(directory, ASSET + ".new");
            try (InputStream source = context.getAssets().open(ASSET)) {
                Files.copy(source, pending.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            Files.move(pending.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE);
        }
        database = SQLiteDatabase.openDatabase(target.getPath(), null,
                SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS);
        return database;
    }

    static final class Result {
        final Entry entry;
        final boolean failed;

        Result(Entry entry, boolean failed) {
            this.entry = entry;
            this.failed = failed;
        }
    }

    static final class Entry {
        final String key;
        final String word;
        final String phonetic;
        final String translation;
        final String definition;

        Entry(String key, String word, String phonetic, String translation, String definition) {
            this.key = key;
            this.word = word;
            this.phonetic = phonetic;
            this.translation = translation;
            this.definition = definition;
        }
    }
}
