package android.os;

/**
 * Stub of Samsung's android.os.SemSystemProperties so that Samsung apps
 * can start on non-Samsung ROMs. All getters return the caller's default.
 * author: xiaoman & miskey0319
 */
public final class SemSystemProperties {

    private SemSystemProperties() {}

    public static String get(String key) { return null; }

    public static String get(String key, String def) { return def; }

    public static int getInt(String key, int def) { return def; }

    public static int getInt(String key, int def, int def2) { return def; }

    public static long getLong(String key, long def) { return def; }

    public static boolean getBoolean(String key, boolean def) { return def; }

    public static boolean getBoolean(String key) { return false; }

    public static void set(String key, String value) {}

    public static void set(String key, long value) {}

    public static boolean isFakeProperty(String key) { return false; }
}
