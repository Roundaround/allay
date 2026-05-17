package me.roundaround.allay.resources;

import me.roundaround.allay.classtweaker.ClassTweaker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LibraryClassTweakerExtractorTest {

    @TempDir
    File tempDir;

    @Test
    void parsesClassTweakerFromBundleJar() throws IOException {
        File jar = makeJar("samplelib-core.jar",
                "samplelib.classtweaker",
                """
                        classTweaker v1 official
                        accessible class net/example/Foo
                        """);
        List<ClassTweaker> extracted = LibraryClassTweakerExtractor.extract(
                List.of(jar), "samplelib");
        assertEquals(1, extracted.size());
        assertEquals(1, extracted.get(0).entries().size());
        ClassTweaker.ClassTarget t = (ClassTweaker.ClassTarget) extracted.get(0).entries().get(0).target();
        assertEquals("net/example/Foo", t.name());
    }

    @Test
    void parsesAcrossMultipleBundleJars() throws IOException {
        // A real-world library has multiple module JARs all sharing the
        // same libNamespace. Each module may ship a class tweaker; the
        // extractor returns one ClassTweaker per JAR that has one.
        File a = makeJar("samplelib-core.jar", "samplelib.classtweaker",
                "classTweaker v1 official\naccessible class net/example/A\n");
        File b = makeJar("samplelib-gui.jar", "samplelib.classtweaker",
                "classTweaker v1 official\naccessible class net/example/B\n");
        List<ClassTweaker> extracted = LibraryClassTweakerExtractor.extract(
                List.of(a, b), "samplelib");
        assertEquals(2, extracted.size());
    }

    @Test
    void skipsJarsWithoutClassTweaker() throws IOException {
        // A library module that doesn't widen anything ships no
        // .classtweaker file. The extractor silently moves on; consumers
        // of the result iterate over what's present.
        File withCt = makeJar("a.jar", "samplelib.classtweaker",
                "classTweaker v1 official\naccessible class net/example/Foo\n");
        File withoutCt = makeJar("b.jar", "some/other/path.json", "{}");
        List<ClassTweaker> extracted = LibraryClassTweakerExtractor.extract(
                List.of(withCt, withoutCt), "samplelib");
        assertEquals(1, extracted.size());
    }

    @Test
    void skipsNonExistentJarFilesSilently() throws IOException {
        // Unresolved artifacts (e.g. javadoc that didn't materialize)
        // appear in the bundle config as java.io.File but don't exist
        // on disk. Bail rather than crashing.
        File missing = new File(tempDir, "does-not-exist.jar");
        assertTrue(!missing.exists());
        List<ClassTweaker> extracted = LibraryClassTweakerExtractor.extract(
                List.of(missing), "samplelib");
        assertEquals(0, extracted.size());
    }

    @Test
    void parseErrorIncludesJarFilenameForActionability() throws IOException {
        // Library JAR ships a malformed class tweaker — the build-log
        // error should point at the JAR so the user knows which library
        // is wrong, not just what the syntax error was.
        File jar = makeJar("broken-lib.jar", "samplelib.classtweaker",
                "classTweaker v1 named\n");  // wrong namespace
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> LibraryClassTweakerExtractor.extract(List.of(jar), "samplelib"));
        assertTrue(ex.getMessage().contains("broken-lib.jar"),
                "Error names the offending JAR: " + ex.getMessage());
        assertTrue(ex.getMessage().contains("official"),
                "Underlying parser error preserved: " + ex.getMessage());
    }

    @Test
    void usesLibNamespaceToLocateFile() throws IOException {
        // Filename is `{libNamespace}.classtweaker`. A different lib's
        // file at a different namespace path is not picked up.
        File jar = makeJar("other-lib.jar", "other.classtweaker",
                "classTweaker v1 official\naccessible class net/example/Foo\n");
        // Looking for `samplelib.classtweaker` — won't find anything.
        List<ClassTweaker> empty = LibraryClassTweakerExtractor.extract(
                List.of(jar), "samplelib");
        assertEquals(0, empty.size());
        // But looking for `other.classtweaker` — finds it.
        List<ClassTweaker> found = LibraryClassTweakerExtractor.extract(
                List.of(jar), "other");
        assertEquals(1, found.size());
    }

    private File makeJar(String jarName, String entryPath, String content) throws IOException {
        File jar = new File(tempDir, jarName);
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(jar.toPath()))) {
            jos.putNextEntry(new JarEntry(entryPath));
            jos.write(content.getBytes(StandardCharsets.UTF_8));
            jos.closeEntry();
        }
        return jar;
    }
}
