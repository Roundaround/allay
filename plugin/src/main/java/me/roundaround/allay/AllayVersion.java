package me.roundaround.allay;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/**
 * Reads Allay's own version from the {@code version.properties} resource
 * stamped into the plugin jar at build time. Cached after first read; safe
 * to call from any code path that has the plugin classloader.
 */
public final class AllayVersion {
    private static final String RESOURCE = "/me/roundaround/allay/version.properties";
    private static final String UNKNOWN = "unknown";

    private static volatile String cached;

    private AllayVersion() {
    }

    public static String read() {
        String v = cached;
        if (v == null) {
            v = readFromResource();
            cached = v;
        }
        return v;
    }

    private static String readFromResource() {
        try (InputStream in = AllayVersion.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                return UNKNOWN;
            }
            Properties properties = new Properties();
            properties.load(in);
            String value = properties.getProperty("version");
            return value == null || value.isBlank() ? UNKNOWN : value;
        } catch (IOException e) {
            return UNKNOWN;
        }
    }
}
