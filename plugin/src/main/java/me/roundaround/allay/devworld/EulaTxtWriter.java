package me.roundaround.allay.devworld;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Writes {@code eula.txt} (SPEC §5.11) — a Java {@link Properties} file
 * with {@code eula=true} and a header pointing at Microsoft's EULA URL.
 *
 * <p>{@code Properties.store(...)} is intentional rather than a
 * hand-written line write: it ensures the file shape matches what
 * Minecraft itself produces when accepting the EULA, including the
 * timestamp comment line {@code Properties} appends. A plain
 * {@code Files.writeString} would diverge subtly and could confuse a
 * server that expects the timestamp line.
 */
public final class EulaTxtWriter {

    private static final String COMMENT =
            "Written automatically by the Allay Gradle plugin. "
                    + "See EULA at https://aka.ms/MinecraftEULA.";

    private EulaTxtWriter() {
    }

    public static void write(Path target) throws IOException {
        Files.createDirectories(target.getParent() == null ? target : target.getParent());
        Properties properties = new Properties();
        properties.setProperty("eula", "true");
        try (OutputStream out = Files.newOutputStream(target)) {
            properties.store(out, COMMENT);
        }
    }
}
