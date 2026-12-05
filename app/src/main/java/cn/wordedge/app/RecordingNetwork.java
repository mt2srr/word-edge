package cn.wordedge.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

final class RecordingNetwork {
    private static final String AGENT = "WordEdge/0.7 (Android English pronunciation player)";
    private static final int CONNECT_MS = 6000;
    private static final int READ_MS = 8000;
    private static long waitUntil;
    private static long nextMetadataAt;

    static final class Failure extends IOException {
        final long retryAt;

        Failure(String message, long retryAt) {
            super(message);
            this.retryAt = retryAt;
        }
    }

    private RecordingNetwork() {}

    static void download(Context context, RecordingCatalog.Clip clip, File temporary) throws IOException {
        if (!RecordingCatalog.safeUrl(clip.url(), "upload.wikimedia.org")) {
            throw new IOException("Invalid recording URL");
        }
        HttpURLConnection connection = connect(context, clip.url());
        try {
            checkStatus(connection);
            String type = connection.getContentType();
            if (type == null || !(type.startsWith("audio/") || type.startsWith("application/ogg")
                    || type.startsWith("application/octet-stream"))) {
                throw new IOException("Unexpected recording content type");
            }
            long length = connection.getContentLengthLong();
            if (length >= 0 && length != clip.bytes()) throw new IOException("Unexpected recording length");
            try (InputStream input = connection.getInputStream()) {
                RecordingValidation.copy(input, temporary, clip);
            }
        } finally {
            connection.disconnect();
        }
    }

    static JSONObject query(Context context, String host, String parameters) throws IOException {
        if (!"en.wiktionary.org".equals(host) && !"commons.wikimedia.org".equals(host)) {
            throw new IOException("Invalid metadata host");
        }
        paceMetadata();
        String url = "https://" + host + "/w/api.php?action=query&format=json&formatversion=2&maxlag=5&"
                + parameters;
        HttpURLConnection connection = connect(context, url);
        try {
            checkStatus(connection);
            try (InputStream input = connection.getInputStream()) {
                JSONObject result = new JSONObject(new String(read(input, 6 * 1024 * 1024), StandardCharsets.UTF_8));
                JSONObject error = result.optJSONObject("error");
                if (error != null) {
                    long retryAt = System.currentTimeMillis() + 60000;
                    if ("maxlag".equals(error.optString("code")) || "ratelimited".equals(error.optString("code"))) {
                        postpone(retryAt);
                    }
                    throw new Failure("Metadata service unavailable", retryAt);
                }
                if (!result.has("query")) throw new IOException("Metadata response has no results");
                return result.getJSONObject("query");
            } catch (JSONException error) {
                throw new IOException("Invalid metadata response", error);
            }
        } finally {
            connection.disconnect();
        }
    }

    static JSONArray pages(JSONObject query) throws IOException {
        JSONArray pages = query.optJSONArray("pages");
        if (pages == null) throw new IOException("Metadata response has no pages");
        return pages;
    }

    static String encode(String value) {
        try {
            return URLEncoder.encode(value, StandardCharsets.UTF_8.name());
        } catch (java.io.UnsupportedEncodingException error) {
            throw new AssertionError(error);
        }
    }

    static byte[] read(InputStream input, int maximum) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] bytes = new byte[16384];
        int count;
        while ((count = input.read(bytes)) != -1) {
            if (output.size() + count > maximum) throw new IOException("Response exceeds size limit");
            output.write(bytes, 0, count);
        }
        return output.toByteArray();
    }

    static synchronized long retryAt() {
        return waitUntil;
    }

    private static synchronized void postpone(long retryAt) {
        waitUntil = Math.max(waitUntil, retryAt);
    }

    private static void paceMetadata() throws IOException {
        long delay;
        synchronized (RecordingNetwork.class) {
            long now = System.currentTimeMillis();
            delay = Math.max(0, nextMetadataAt - now);
            nextMetadataAt = now + delay + 350;
        }
        if (delay == 0) return;
        try {
            Thread.sleep(delay);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException("Recording request cancelled", error);
        }
    }

    private static HttpURLConnection connect(Context context, String url) throws IOException {
        if (!RecordingOptions.networkAllowed(context)) throw new IOException("Recording network not available");
        long retryAt = retryAt();
        if (retryAt > System.currentTimeMillis()) throw new Failure("Recording service is throttled", retryAt);
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(CONNECT_MS);
        connection.setReadTimeout(READ_MS);
        connection.setRequestProperty("User-Agent", AGENT);
        return connection;
    }

    private static void checkStatus(HttpURLConnection connection) throws IOException {
        int status = connection.getResponseCode();
        if (status == 200) return;
        if (status == 429 || status == 503) {
            long now = System.currentTimeMillis();
            long retryAt = now + 60000;
            String retry = connection.getHeaderField("Retry-After");
            if (retry != null) {
                try {
                    retryAt = now + Math.max(1000, Long.parseLong(retry) * 1000);
                } catch (NumberFormatException ignored) {
                    try {
                        retryAt = Math.max(now + 1000, ZonedDateTime.parse(retry,
                                DateTimeFormatter.RFC_1123_DATE_TIME.withLocale(Locale.US)).toInstant().toEpochMilli());
                    } catch (RuntimeException invalidDate) {
                        // Use the default backoff when the service sends no usable retry time.
                    }
                }
            }
            postpone(retryAt);
            throw new Failure("Recording HTTP " + status, retryAt);
        }
        throw new IOException("Recording HTTP " + status);
    }
}
