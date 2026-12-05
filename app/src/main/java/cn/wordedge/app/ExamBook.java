package cn.wordedge.app;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

enum ExamBook {
    CET4("cet4", R.string.study_cet4),
    CET6("cet6", R.string.study_cet6),
    KAOYAN("kaoyan", R.string.study_kaoyan);

    private static Map<String, EnumSet<ExamBook>> membership;
    final String id;
    final int label;
    private List<WordQuery> words;

    ExamBook(String id, int label) {
        this.id = id;
        this.label = label;
    }

    static ExamBook selected(Context context) {
        String id = Preferences.get(context).getString(Preferences.STUDY_BOOK, CET4.id);
        for (ExamBook book : values()) {
            if (book.id.equals(id)) {
                return book;
            }
        }
        return CET4;
    }

    static void labels(Context context, String key, Consumer<String> onResult) {
        Context app = context.getApplicationContext();
        WordHistory.execute(app, database -> {
            try {
                if (membership == null) {
                    Map<String, EnumSet<ExamBook>> index = new HashMap<>();
                    for (ExamBook book : values()) {
                        for (WordQuery word : book.words(app)) {
                            index.computeIfAbsent(word.key, ignored -> EnumSet.noneOf(ExamBook.class))
                                    .add(book);
                        }
                    }
                    membership = index;
                }
                EnumSet<ExamBook> matches = membership.get(key);
                if (matches == null) {
                    return app.getString(R.string.entry_custom);
                }
                List<String> labels = new ArrayList<>(matches.size());
                for (ExamBook book : matches) {
                    labels.add(app.getString(book.label));
                }
                return String.join(" · ", labels);
            } catch (IOException error) {
                Log.w("ExamBook", "Could not load book membership", error);
                return app.getString(R.string.entry_books_failed);
            }
        }, onResult);
    }

    // Called by the study plan and the membership index on the database worker.
    synchronized List<WordQuery> words(Context context) throws IOException {
        if (words != null) {
            return words;
        }
        List<WordQuery> entries = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                context.getAssets().open("exam-books/" + id + ".txt"), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                WordQuery query = WordQuery.from(line);
                if (query == null) {
                    throw new IOException("Invalid word in " + id);
                }
                entries.add(query);
            }
        }
        if (entries.isEmpty()) {
            throw new IOException("Empty word list: " + id);
        }
        words = Collections.unmodifiableList(entries);
        return words;
    }
}
