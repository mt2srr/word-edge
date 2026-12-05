package cn.wordedge.app;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;

import java.util.Locale;

final class RecordingOptions {
    static final String MODE = "recording_mode";
    static final String ACCENT = "recording_accent";
    static final String OTHER_ACCENTS = "recording_other_accents";
    static final String MOBILE = "recording_mobile";
    static final String CACHE_MIB = "recording_cache_mib";
    static final int DEFAULT_CACHE_MIB = 128;

    enum Mode {
        PREFER(R.string.recording_prefer), HUMAN(R.string.recording_human), SYSTEM(R.string.recording_system);

        final int label;

        Mode(int label) {
            this.label = label;
        }
    }

    enum Accent {
        US(R.string.recording_us), GB(R.string.recording_gb), EN(R.string.recording_en);

        final int label;

        Accent(int label) {
            this.label = label;
        }

        static Accent from(Locale locale) {
            return switch (locale.getCountry()) {
                case "US" -> US;
                case "GB" -> GB;
                default -> EN;
            };
        }
    }

    private RecordingOptions() {}

    static Mode mode(Context context) {
        return Mode.valueOf(Preferences.get(context).getString(MODE, Mode.PREFER.name()));
    }

    static Accent accent(Context context) {
        String chosen = Preferences.get(context).getString(ACCENT, null);
        if (chosen != null) return Accent.valueOf(chosen);
        String voice = Preferences.get(context).getString(Preferences.SPEECH_VOICE, "")
                .toLowerCase(Locale.ROOT);
        return voice.matches(".*(?:en[-_]gb|en[-_]uk|eng[-_]gbr|british).*") ? Accent.GB : Accent.US;
    }

    static boolean otherAccents(Context context) {
        return Preferences.get(context).getBoolean(OTHER_ACCENTS, true);
    }

    static boolean mobile(Context context) {
        return Preferences.get(context).getBoolean(MOBILE, false);
    }

    static long cacheLimit(Context context) {
        return 1024L * 1024L * Preferences.get(context).getInt(CACHE_MIB, DEFAULT_CACHE_MIB);
    }

    static boolean networkAllowed(Context context) {
        NetworkCapabilities active = network(context);
        return active != null && (mobile(context)
                || active.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                || active.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET));
    }

    static boolean online(Context context) {
        return network(context) != null;
    }

    private static NetworkCapabilities network(Context context) {
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        android.net.Network network = manager.getActiveNetwork();
        NetworkCapabilities active = network == null ? null : manager.getNetworkCapabilities(network);
        return active != null && active.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ? active : null;
    }

    static float speed(Context context, float multiplier) {
        return Preferences.get(context).getInt(Preferences.SPEECH_SPEED, 100) / 100f * multiplier;
    }
}
