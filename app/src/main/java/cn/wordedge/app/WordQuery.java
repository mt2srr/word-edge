package cn.wordedge.app;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

final class WordQuery {
    private static final String LETTER = "[\\p{L}&&\\p{IsLatin}]";
    private static final String WORD = LETTER + "+(?:['’‐‑–-]" + LETTER + "+)*";
    static final Pattern TOKEN = Pattern.compile(WORD);
    private static final Pattern PHRASE = Pattern.compile(WORD + "(?: " + WORD + ")*");
    private static final Pattern EDGES = Pattern.compile("^\\p{P}+|\\p{P}+$");
    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\p{Z}]+");

    final String display;
    final String key;

    private WordQuery(String display) {
        this.display = display;
        this.key = display.toLowerCase(Locale.ROOT)
                .replace('’', '\'').replace('‐', '-').replace('‑', '-').replace('–', '-');
    }

    static WordQuery from(CharSequence source) {
        if (source == null || source.length() > 100) {
            return null;
        }
        String word = Normalizer.normalize(source, Normalizer.Form.NFKC);
        word = WHITESPACE.matcher(word).replaceAll(" ").trim();
        word = EDGES.matcher(word).replaceAll("").trim();
        if (word.length() > 80 || !PHRASE.matcher(word).matches()) {
            return null;
        }
        return new WordQuery(word);
    }
}
