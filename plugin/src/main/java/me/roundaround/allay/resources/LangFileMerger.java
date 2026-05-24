package me.roundaround.allay.resources;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Loader-agnostic lang-file merge step from SPEC §5.5 step 1. Walks a list
 * of {@code .json} sources (project resources, eventually library JAR
 * extracts during populateModResources), groups them by filename, unions their entries
 * (later sources win on key collisions), sorts by key, expands
 * {@code ${name}} tokens against the supplied bindings, and writes one
 * merged file per language under {@code {outputDir}/{filename}}.
 *
 * <p>Output is pretty-printed JSON to keep diffs readable; consumers
 * shouldn't notice a size difference at runtime.
 */
public final class LangFileMerger {

    private static final Pattern TOKEN = Pattern.compile("\\$\\{([a-zA-Z_][a-zA-Z0-9_]*)\\}");
    private static final Type STRING_MAP_TYPE = new TypeToken<Map<String, String>>() {
    }.getType();

    private LangFileMerger() {
    }

    /**
     * @param sources    Lang files to merge. Files not ending in {@code .json} are skipped.
     * @param bindings   Token bindings — every {@code ${name}} match in a value is
     *                   substituted with {@code bindings.get(name)}; unmatched tokens
     *                   are left in place verbatim.
     * @param outputDir  Directory to write merged files into. Created if missing.
     * @return The set of filenames that were written, in the order they were processed.
     */
    public static List<String> merge(List<Path> sources, Map<String, String> bindings, Path outputDir)
            throws IOException {
        Map<String, List<Path>> grouped = new LinkedHashMap<>();
        for (Path source : sources) {
            String name = source.getFileName().toString();
            if (!name.endsWith(".json")) {
                continue;
            }
            grouped.computeIfAbsent(name, k -> new ArrayList<>()).add(source);
        }

        Files.createDirectories(outputDir);
        Gson reader = new Gson();
        Gson writer = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
        List<String> writtenFiles = new ArrayList<>();

        for (Map.Entry<String, List<Path>> entry : grouped.entrySet()) {
            // LinkedHashMap during merge so the SHAPE is stable across runs even before the
            // final TreeMap-based sort. TreeMap pass below produces the canonical order.
            Map<String, String> merged = new LinkedHashMap<>();
            for (Path source : entry.getValue()) {
                Map<String, String> entries = reader.fromJson(Files.readString(source), STRING_MAP_TYPE);
                if (entries != null) {
                    merged.putAll(entries);
                }
            }

            // Expand tokens in BOTH keys and values. Library lang files
            // typically prefix every key with `${modId}.` so the merged
            // file uses the consumer's namespace at runtime — leaving
            // tokens unexpanded in keys means Component.translatable(...)
            // lookups never resolve.
            Map<String, String> expanded = new TreeMap<>();
            for (Map.Entry<String, String> kv : merged.entrySet()) {
                expanded.put(
                        expandTokens(kv.getKey(), bindings),
                        expandTokens(kv.getValue(), bindings));
            }

            Path target = outputDir.resolve(entry.getKey());
            Files.writeString(target, writer.toJson(expanded));
            writtenFiles.add(entry.getKey());
        }
        return writtenFiles;
    }

    /**
     * Expands {@code ${name}} tokens against {@code bindings}. Unmatched
     * tokens are left in place — this matches the predecessor's behavior
     * and lets consumers use literal {@code ${name}} strings safely as
     * long as they avoid the bindings' keys.
     */
    static String expandTokens(String value, Map<String, String> bindings) {
        if (value == null || value.indexOf('$') < 0) {
            return value;
        }
        Matcher m = TOKEN.matcher(value);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String key = m.group(1);
            String replacement = bindings.containsKey(key) ? bindings.get(key) : m.group();
            m.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(out);
        return out.toString();
    }
}
