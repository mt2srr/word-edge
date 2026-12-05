package cn.wordedge.app;

import android.content.Context;
import android.text.Html;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class RecordingDiscovery {
    private static final String POS = "noun|verb|adjective|adverb|past|present";
    private static final Pattern HEADING = Pattern.compile("(?m)^(={2,6})[ \\t]*(.*?)[ \\t]*\\1[ \\t]*$");
    private static final Pattern AUDIO = Pattern.compile(
            "\\{\\{\\s*audio(?:-IPA)?\\s*\\|\\s*en\\s*\\|\\s*([^|{}]+?\\.(?:ogg|oga|opus|wav|mp3|flac))"
                    + "\\s*(?:\\|([^{}]*))?\\}\\}", Pattern.CASE_INSENSITIVE);
    private static final Pattern FILE_PREFIX = Pattern.compile(
            "^en(?:[- ](?:us|usa|uk|gb|au|ca|nz|ie|in|sc|rp))?[- ]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern FILE_SUFFIX = Pattern.compile(
            "\\s*(?:[- ]\\s*(?:" + POS + "|\\d+)(?:[- ]\\d+)?|\\((?:" + POS + "|\\d+)\\))$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern TEXT = Pattern.compile("(?:^|\\|)\\s*text\\s*=\\s*([^|]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ACCENT = Pattern.compile("(?:^|\\|)\\s*a\\s*=\\s*([^|]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern US = Pattern.compile("\\b(?:us|usa|ga|genam|american|california|new jersey)\\b");
    private static final Pattern GB = Pattern.compile("\\b(?:uk|gb|rp|british|england|london|ssbe)\\b");
    private static final Pattern PART = Pattern.compile("\\b(" + POS + ")\\b", Pattern.CASE_INSENSITIVE);

    record Reference(String title, RecordingOptions.Accent accent, String variant) {}
    record Result(List<RecordingCatalog.Clip> clips, boolean ambiguous) {}

    private RecordingDiscovery() {}

    static Result lookup(Context context, WordQuery word) throws IOException {
        JSONObject query = RecordingNetwork.query(context, "en.wiktionary.org",
                "prop=revisions&rvprop=content&rvslots=main&titles=" + RecordingNetwork.encode(word.key));
        String content = "";
        JSONArray pages = RecordingNetwork.pages(query);
        for (int i = 0; i < pages.length(); i++) {
            JSONObject page = pages.optJSONObject(i);
            if (page == null || !sameForm(page.optString("title"), word.key)) continue;
            JSONArray revisions = page.optJSONArray("revisions");
            if (revisions == null) {
                if (page.optBoolean("missing")) break;
                throw new IOException("Wiktionary revisions were unavailable");
            }
            JSONObject revision = revisions.optJSONObject(0);
            JSONObject slots = revision == null ? null : revision.optJSONObject("slots");
            JSONObject main = slots == null ? null : slots.optJSONObject("main");
            if (main == null || !main.has("content")) throw new IOException("Wiktionary content was unavailable");
            content = main.optString("content");
            break;
        }
        List<Reference> references = references(word.key, content);
        boolean ambiguous = references.stream().anyMatch(ref -> !ref.variant.isEmpty());
        if (references.isEmpty()) return new Result(List.of(), ambiguous);
        List<String> titles = new ArrayList<>();
        for (Reference ref : references) {
            if (titles.size() == 30) break;
            if (!titles.contains(ref.title)) titles.add(ref.title);
        }
        List<String> requested = new ArrayList<>(titles.size());
        for (String title : titles) requested.add("File:" + title);
        JSONObject commons = RecordingNetwork.query(context, "commons.wikimedia.org",
                "prop=imageinfo&iiprop=url%7Csize%7Csha1%7Cmime%7Ctimestamp%7Cextmetadata"
                        + "&iiextmetadatafilter=Artist%7CLicenseShortName%7CLicenseUrl%7CRestrictions"
                        + "&redirects=1&titles=" + RecordingNetwork.encode(String.join("|", requested)));
        Map<String, String> aliases = new HashMap<>();
        readAliases(commons.optJSONArray("normalized"), aliases);
        readAliases(commons.optJSONArray("redirects"), aliases);
        Map<String, JSONObject> files = new HashMap<>();
        JSONArray returned = RecordingNetwork.pages(commons);
        for (int i = 0; i < returned.length(); i++) {
            JSONObject page = returned.optJSONObject(i);
            if (page != null) files.put(fileKey(page.optString("title")), page);
        }
        Map<String, RecordingCatalog.Clip> clips = new LinkedHashMap<>();
        for (Reference ref : references) {
            String name = fileKey(ref.title);
            for (int i = 0; i < 3 && aliases.containsKey(name); i++) name = aliases.get(name);
            RecordingCatalog.Clip clip = metadata(files.get(name), word.key, ref);
            if (clip != null) {
                String group = clip.accent().name() + "/" + clip.variant();
                RecordingCatalog.Clip previous = clips.get(group);
                if (previous == null || clip.title().compareTo(previous.title()) < 0) clips.put(group, clip);
            }
        }
        return new Result(List.copyOf(clips.values()), ambiguous);
    }

    static List<Reference> references(String word, String text) {
        Matcher headings = HEADING.matcher(text);
        List<String> names = new ArrayList<>();
        List<Integer> levels = new ArrayList<>();
        List<Integer> starts = new ArrayList<>();
        List<Integer> ends = new ArrayList<>();
        while (headings.find()) {
            levels.add(headings.group(1).length());
            names.add(headings.group(2).trim());
            starts.add(headings.start());
            ends.add(headings.end());
        }
        int englishBlocks = 0;
        boolean english = false;
        for (int i = 0; i < names.size(); i++) {
            if (levels.get(i) == 2) english = "English".equals(names.get(i));
            if (english && "Pronunciation".equals(names.get(i))) englishBlocks++;
        }
        Map<String, Reference> results = new LinkedHashMap<>();
        String etymology = "";
        english = false;
        for (int i = 0; i < names.size(); i++) {
            String heading = names.get(i);
            int level = levels.get(i);
            if (level == 2) {
                english = "English".equals(heading);
                etymology = "";
            }
            if (!english) continue;
            if (heading.startsWith("Etymology ")) etymology = heading.substring("Etymology ".length());
            if (!"Pronunciation".equals(heading)) continue;
            int end = text.length();
            for (int j = i + 1; j < names.size(); j++) {
                if (levels.get(j) <= level) {
                    end = starts.get(j);
                    break;
                }
            }
            String body = text.substring(ends.get(i), end);
            Matcher audio = AUDIO.matcher(body);
            while (audio.find()) {
                String title = audio.group(1).replace('_', ' ').trim();
                String args = audio.group(2) == null ? "" : audio.group(2);
                if (!exactForm(title, args, word)) continue;
                int lineStart = body.lastIndexOf('\n', audio.start()) + 1;
                int lineEnd = body.indexOf('\n', audio.end());
                String line = body.substring(lineStart, lineEnd < 0 ? body.length() : lineEnd);
                Matcher part = PART.matcher(title.substring(0, title.lastIndexOf('.')) + " " + line);
                String variant = part.find() ? part.group(1).toLowerCase(Locale.ROOT)
                        : englishBlocks > 1 && !etymology.isEmpty() ? "etymology " + etymology : "";
                Reference ref = new Reference(title, accent(title, args), variant);
                results.putIfAbsent(title + "/" + variant, ref);
            }
        }
        return List.copyOf(results.values());
    }

    private static boolean exactForm(String title, String arguments, String key) {
        String stem = title.substring(0, title.lastIndexOf('.')).replace('_', ' ').trim();
        if (stem.startsWith("LL-Q1860 (eng)-")) {
            String lower = stem.toLowerCase(Locale.ROOT);
            return lower.endsWith("-" + key) || lower.endsWith("-" + key.replace(' ', '-'));
        }
        stem = FILE_PREFIX.matcher(stem).replaceFirst("");
        if (!sameForm(stem, key)) stem = FILE_SUFFIX.matcher(stem).replaceFirst("");
        Matcher alternate = TEXT.matcher(arguments);
        return (!alternate.find() || sameForm(alternate.group(1), key))
                && (sameForm(stem, key) || sameForm(stem.replace('-', ' '), key));
    }

    private static boolean sameForm(String input, String key) {
        WordQuery form = WordQuery.from(input.replace('_', ' '));
        return form != null && form.key.equals(key);
    }

    private static RecordingOptions.Accent accent(String title, String arguments) {
        Matcher label = ACCENT.matcher(arguments);
        String explicit = (label.find() ? label.group(1) : arguments).toLowerCase(Locale.ROOT);
        RecordingOptions.Accent named = US.matcher(explicit).find() ? RecordingOptions.Accent.US
                : GB.matcher(explicit).find() ? RecordingOptions.Accent.GB : RecordingOptions.Accent.EN;
        String lower = title.toLowerCase(Locale.ROOT);
        RecordingOptions.Accent file = lower.matches("^en[- ](?:us|usa)[- ].*") ? RecordingOptions.Accent.US
                : lower.matches("^en[- ](?:uk|gb)[- ].*") ? RecordingOptions.Accent.GB : RecordingOptions.Accent.EN;
        if (named == RecordingOptions.Accent.EN) return file;
        return file == RecordingOptions.Accent.EN || named == file ? named : RecordingOptions.Accent.EN;
    }

    private static void readAliases(JSONArray list, Map<String, String> aliases) {
        if (list == null) return;
        for (int i = 0; i < list.length(); i++) {
            JSONObject entry = list.optJSONObject(i);
            if (entry != null) {
                String from = fileKey(entry.optString("from"));
                String to = fileKey(entry.optString("to"));
                if (!from.equals(to)) aliases.put(from, to);
            }
        }
    }

    private static String fileKey(String name) {
        if (name.startsWith("File:")) name = name.substring(5);
        name = name.replace('_', ' ').trim();
        return name.isEmpty() ? name : name.substring(0, 1).toUpperCase(Locale.ROOT) + name.substring(1);
    }

    private static RecordingCatalog.Clip metadata(JSONObject page, String word, Reference reference) {
        if (page == null || !"local".equals(page.optString("imagerepository"))) return null;
        JSONArray rows = page.optJSONArray("imageinfo");
        JSONObject info = rows == null ? null : rows.optJSONObject(0);
        JSONObject ext = info == null ? null : info.optJSONObject("extmetadata");
        if (ext == null || !value(ext, "Restrictions").isEmpty()) return null;
        String license = value(ext, "LicenseShortName");
        String licenseUrl = value(ext, "LicenseUrl");
        if (license.equals("Public domain")) licenseUrl = "https://creativecommons.org/publicdomain/mark/1.0/";
        if (licenseUrl.startsWith("http://")) licenseUrl = "https://" + licenseUrl.substring(7);
        String title = page.optString("title");
        RecordingCatalog.Clip clip = new RecordingCatalog.Clip(word, reference.accent, reference.variant,
                info.optString("sha1"), title.startsWith("File:") ? title.substring(5) : title,
                cleanUrl(info.optString("url")), cleanUrl(info.optString("descriptionurl")),
                value(ext, "Artist"), license, licenseUrl, info.optLong("size"), info.optString("mime"),
                info.optDouble("duration"), info.optString("timestamp"));
        return clip.valid() ? clip : null;
    }

    private static String value(JSONObject ext, String key) {
        JSONObject field = ext.optJSONObject(key);
        if (field == null) return "";
        return Html.fromHtml(field.optString("value"), Html.FROM_HTML_MODE_COMPACT)
                .toString().trim().replaceAll("\\s+", " ");
    }

    private static String cleanUrl(String value) {
        try {
            URI parsed = URI.create(value);
            return parsed.getScheme() + "://" + parsed.getRawAuthority() + parsed.getRawPath();
        } catch (IllegalArgumentException error) {
            return "";
        }
    }
}
