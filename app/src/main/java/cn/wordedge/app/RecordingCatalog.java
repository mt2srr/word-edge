package cn.wordedge.app;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class RecordingCatalog {
    static final String INDEX = "recordings/catalog.json";
    static final String BUNDLED = "recordings/bundled/";
    static final long MAX_CLIP = 5L * 1024 * 1024;

    record Clip(String word, RecordingOptions.Accent accent, String variant, String id, String title,
                String url, String page, String author, String license, String licenseUrl, long bytes,
                String mime, double duration, String version) {
        static Clip parse(JSONObject object) throws JSONException {
            return new Clip(object.getString("word"), RecordingOptions.Accent.valueOf(object.getString("accent")),
                    object.getString("variant"), object.getString("id"), object.getString("title"),
                    object.getString("url"), object.getString("page"), object.getString("author"),
                    object.getString("license"), object.getString("licenseUrl"), object.getLong("bytes"),
                    object.getString("mime"), object.getDouble("duration"), object.getString("version"));
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("word", word).put("accent", accent.name()).put("variant", variant)
                    .put("id", id).put("title", title).put("url", url).put("page", page)
                    .put("author", author).put("license", license).put("licenseUrl", licenseUrl)
                    .put("bytes", bytes).put("mime", mime).put("duration", duration).put("version", version);
        }

        boolean valid() {
            WordQuery query = WordQuery.from(word);
            return query != null && query.key.equals(word) && id.matches("[0-9a-f]{40}")
                    && bytes > 0 && bytes <= MAX_CLIP && duration >= .15 && duration <= 8
                    && (mime.startsWith("audio/") || mime.equals("application/ogg"))
                    && safeUrl(url, "upload.wikimedia.org") && safeUrl(page, "commons.wikimedia.org")
                    && safeUrl(licenseUrl, "creativecommons.org") && !author.trim().isEmpty()
                    && (license.equals("Public domain")
                        || license.matches("CC (?:BY(?:-SA)?|CC0) [0-9.]+(?: [A-Za-z0-9 -]+)?"))
                    && !version.isEmpty() && !title.isEmpty();
        }
    }

    private static RecordingCatalog instance;
    final String version;
    private final Map<String, List<Clip>> byWord = new HashMap<>();
    private final Map<String, Clip> byId = new HashMap<>();
    private final Set<String> ambiguous = new HashSet<>();
    private final Set<String> bundled = new HashSet<>();

    private RecordingCatalog(Context context) throws IOException, JSONException {
        JSONObject data;
        try (InputStream stream = context.getAssets().open(INDEX)) {
            data = new JSONObject(new String(RecordingNetwork.read(stream, 24 * 1024 * 1024),
                    StandardCharsets.UTF_8));
        }
        if (data.getInt("format") != 1) throw new IOException("Unknown recording catalog format");
        version = data.getString("version");
        JSONArray records = data.getJSONArray("recordings");
        for (int i = 0; i < records.length(); i++) {
            Clip clip = Clip.parse(records.getJSONObject(i));
            if (clip.valid()) {
                byWord.computeIfAbsent(clip.word(), ignored -> new ArrayList<>()).add(clip);
                byId.putIfAbsent(clip.id(), clip);
            }
        }
        JSONArray variants = data.getJSONArray("ambiguous");
        for (int i = 0; i < variants.length(); i++) ambiguous.add(variants.getString(i));
        String[] embedded = context.getAssets().list("recordings/bundled");
        if (embedded != null) {
            for (String id : embedded) {
                if (byId.containsKey(id)) bundled.add(id);
            }
        }
    }

    private RecordingCatalog() {
        version = "";
    }

    static synchronized RecordingCatalog get(Context context) {
        if (instance == null) {
            try {
                instance = new RecordingCatalog(context.getApplicationContext());
            } catch (IOException | JSONException | IllegalArgumentException error) {
                Log.w("RecordingCatalog", "Could not load pronunciation index", error);
                instance = new RecordingCatalog();
            }
        }
        return instance;
    }

    List<Clip> clips(String word) {
        return byWord.getOrDefault(word, List.of());
    }

    Clip clip(String id) {
        return byId.get(id);
    }

    boolean bundled(String id) {
        return bundled.contains(id);
    }

    boolean ambiguous(String word) {
        return ambiguous.contains(word);
    }

    static boolean safeUrl(String value, String host) {
        try {
            URI uri = URI.create(value);
            return "https".equalsIgnoreCase(uri.getScheme()) && host.equalsIgnoreCase(uri.getHost())
                    && uri.getRawUserInfo() == null && (uri.getPort() == -1 || uri.getPort() == 443);
        } catch (IllegalArgumentException error) {
            return false;
        }
    }
}
