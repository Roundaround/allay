package me.roundaround.allay.resources;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LangFileMergerTest {

    private static final Type STRING_MAP = new TypeToken<Map<String, String>>() {
    }.getType();

    @TempDir
    Path tempDir;

    @Test
    void mergesMultipleSourcesIntoOnePerLanguage() throws IOException {
        Path src1 = tempDir.resolve("src1/en_us.json");
        Path src2 = tempDir.resolve("src2/en_us.json");
        Files.createDirectories(src1.getParent());
        Files.createDirectories(src2.getParent());
        Files.writeString(src1, "{\"item.testmod.b\": \"B\", \"item.testmod.a\": \"A\"}");
        Files.writeString(src2, "{\"item.testmod.c\": \"C\"}");

        Path out = tempDir.resolve("out");
        List<String> written = LangFileMerger.merge(List.of(src1, src2), Map.of(), out);

        assertEquals(List.of("en_us.json"), written);
        Map<String, String> result = readJson(out.resolve("en_us.json"));
        assertEquals(3, result.size());
        assertEquals("A", result.get("item.testmod.a"));
        assertEquals("B", result.get("item.testmod.b"));
        assertEquals("C", result.get("item.testmod.c"));
    }

    @Test
    void laterSourcesWinOnKeyCollision() throws IOException {
        Path src1 = tempDir.resolve("src1/en_us.json");
        Path src2 = tempDir.resolve("src2/en_us.json");
        Files.createDirectories(src1.getParent());
        Files.createDirectories(src2.getParent());
        Files.writeString(src1, "{\"shared\": \"first\"}");
        Files.writeString(src2, "{\"shared\": \"second\"}");

        Path out = tempDir.resolve("out");
        LangFileMerger.merge(List.of(src1, src2), Map.of(), out);

        Map<String, String> result = readJson(out.resolve("en_us.json"));
        assertEquals("second", result.get("shared"));
    }

    @Test
    void perLanguageGroupingProducesOneOutputPerFilename() throws IOException {
        Path en = tempDir.resolve("a/en_us.json");
        Path de = tempDir.resolve("a/de_de.json");
        Path enLib = tempDir.resolve("b/en_us.json");
        Files.createDirectories(en.getParent());
        Files.createDirectories(enLib.getParent());
        Files.writeString(en, "{\"key\": \"hello\"}");
        Files.writeString(de, "{\"key\": \"hallo\"}");
        Files.writeString(enLib, "{\"lib.key\": \"library\"}");

        Path out = tempDir.resolve("out");
        List<String> written = LangFileMerger.merge(List.of(en, de, enLib), Map.of(), out);

        assertTrue(written.contains("en_us.json"));
        assertTrue(written.contains("de_de.json"));
        Map<String, String> enMerged = readJson(out.resolve("en_us.json"));
        assertEquals(2, enMerged.size(), "en_us.json union of project + library entries");
        Map<String, String> deMerged = readJson(out.resolve("de_de.json"));
        assertEquals(1, deMerged.size(), "de_de.json untouched by en source");
    }

    @Test
    void outputEntriesSortedByKey() throws IOException {
        Path src = tempDir.resolve("a/en_us.json");
        Files.createDirectories(src.getParent());
        Files.writeString(src, "{\"zebra\": \"z\", \"apple\": \"a\", \"mango\": \"m\"}");

        Path out = tempDir.resolve("out");
        LangFileMerger.merge(List.of(src), Map.of(), out);

        // TreeMap on the JSON map preserves the alphabetical order in the rendered output.
        String rendered = Files.readString(out.resolve("en_us.json"));
        int appleAt = rendered.indexOf("\"apple\"");
        int mangoAt = rendered.indexOf("\"mango\"");
        int zebraAt = rendered.indexOf("\"zebra\"");
        assertTrue(appleAt < mangoAt && mangoAt < zebraAt,
                "Output entries should be alphabetical: " + rendered);
    }

    @Test
    void tokenExpansionAppliesToValuesWithBindingMatch() throws IOException {
        Path src = tempDir.resolve("a/en_us.json");
        Files.createDirectories(src.getParent());
        Files.writeString(src,
                "{\"plain\": \"hello\", \"branded\": \"Welcome to ${modId}\", \"with_version\": \"${modId} v${version}\"}");

        Path out = tempDir.resolve("out");
        LangFileMerger.merge(List.of(src),
                Map.of("modId", "testmod", "version", "1.0.0"), out);

        Map<String, String> result = readJson(out.resolve("en_us.json"));
        assertEquals("hello", result.get("plain"));
        assertEquals("Welcome to testmod", result.get("branded"));
        assertEquals("testmod v1.0.0", result.get("with_version"));
    }

    @Test
    void unmatchedTokensLeftInPlace() throws IOException {
        Path src = tempDir.resolve("a/en_us.json");
        Files.createDirectories(src.getParent());
        Files.writeString(src, "{\"key\": \"${unknownToken} stays here\"}");

        Path out = tempDir.resolve("out");
        LangFileMerger.merge(List.of(src), Map.of("modId", "testmod"), out);

        Map<String, String> result = readJson(out.resolve("en_us.json"));
        assertEquals("${unknownToken} stays here", result.get("key"));
    }

    @Test
    void emptyInputProducesNoOutputFiles() throws IOException {
        Path out = tempDir.resolve("out");
        List<String> written = LangFileMerger.merge(List.of(), Map.of(), out);
        assertTrue(written.isEmpty());
        assertTrue(Files.exists(out), "Output dir is created even when nothing is written");
        assertFalse(Files.list(out).findAny().isPresent());
    }

    @Test
    void nonJsonSourcesAreIgnored() throws IOException {
        Path json = tempDir.resolve("a/en_us.json");
        Path txt = tempDir.resolve("a/notes.txt");
        Files.createDirectories(json.getParent());
        Files.writeString(json, "{\"k\": \"v\"}");
        Files.writeString(txt, "ignored");

        Path out = tempDir.resolve("out");
        List<String> written = LangFileMerger.merge(List.of(json, txt), Map.of(), out);
        assertEquals(List.of("en_us.json"), written);
        assertFalse(Files.exists(out.resolve("notes.txt")));
    }

    private static Map<String, String> readJson(Path file) throws IOException {
        return new Gson().fromJson(Files.readString(file), STRING_MAP);
    }
}
