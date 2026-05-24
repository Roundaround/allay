package me.roundaround.allay.install;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Reader for the JSON manifest written by {@link ParseLaunchProfileTask}.
 * Mirror of the on-disk shape so the runClient launch wiring can consume
 * the parse output without re-parsing the raw Mojang launch profile.
 */
public final class LaunchProfileManifest {

    private LaunchProfileManifest() {}

    public static LaunchProfile read(Path manifestFile) throws IOException {
        JsonObject root = JsonParser.parseString(Files.readString(manifestFile)).getAsJsonObject();
        String mainClass = root.get("mainClass").getAsString();
        List<String> jvmArgs = stringList(root.getAsJsonArray("jvmArgs"));
        List<String> gameArgs = stringList(root.getAsJsonArray("gameArgs"));
        List<Path> classpath = pathList(root.getAsJsonArray("classpath"));
        Path vanillaMcJar = Path.of(root.get("vanillaMinecraftJar").getAsString());
        return new LaunchProfile(mainClass, jvmArgs, gameArgs, classpath, vanillaMcJar);
    }

    private static List<String> stringList(JsonArray arr) {
        List<String> out = new ArrayList<>(arr.size());
        arr.forEach(e -> out.add(e.getAsString()));
        return out;
    }

    private static List<Path> pathList(JsonArray arr) {
        List<Path> out = new ArrayList<>(arr.size());
        arr.forEach(e -> out.add(Path.of(e.getAsString())));
        return out;
    }
}
