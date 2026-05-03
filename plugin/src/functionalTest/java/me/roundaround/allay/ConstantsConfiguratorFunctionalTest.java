package me.roundaround.allay;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies {@code generateConstants} writes the right Java sources at the
 * spec-required paths, with the spec-required content. Runs the task in
 * isolation so the test stays hermetic — actually compiling the generated
 * sources would require Phase 5's network-dependent game artifacts.
 */
class ConstantsConfiguratorFunctionalTest {

    @TempDir
    File projectDir;

    private static final String GENERATED_PACKAGE_PATH =
            "build/generated/sources/java/constants/com/example/testmod/generated/";

    @Test
    void generatesConstantsClassWithAllAlwaysIncludedKeysAndUserValues() throws IOException {
        writeBuild("""
                allay {
                    constants {
                        put("MAX_ITEMS", 64)
                        put("API_URL", "https://example.com")
                        put("DEBUG", true)
                    }
                }
                """);

        run("generateConstants", "--configuration-cache", "--warning-mode=fail");

        String content = Files.readString(generated("Constants.java"));
        assertTrue(content.contains("package com.example.testmod.generated;"),
                "package statement matches {groupId}.{modId-as-dots}.generated: " + content);
        assertTrue(content.contains("public static final String GROUP_ID = \"com.example\";"));
        assertTrue(content.contains("public static final String MOD_ID = \"testmod\";"));
        assertTrue(content.contains("public static final String VERSION = \"0.1.0\";"));
        assertTrue(content.contains("public static final String MINECRAFT_VERSION = \"26.1\";"));
        assertTrue(content.contains("public static final String FULL_VERSION = \"0.1.0+26.1\";"));
        assertTrue(content.contains("public static final String GRADLE_PLUGIN_VERSION = \"0.1.0-SNAPSHOT\";"));
        assertTrue(content.contains("public static final int MAX_ITEMS = 64;"),
                "user int value emitted as primitive int: " + content);
        assertTrue(content.contains("public static final String API_URL = \"https://example.com\";"),
                "user String value emitted with @NotNull String type: " + content);
        assertTrue(content.contains("public static final boolean DEBUG = true;"));
        assertTrue(content.contains("private Constants() {}"));
        assertTrue(content.contains("@SuppressWarnings(\"unused\")"));
    }

    @Test
    void generatesVariantEnumAndActiveVariantConstantWhenVariantsConfigured() throws IOException {
        writeBuild("""
                allay {
                    variants {
                        create("ALPHA", "beta-test")
                    }
                }
                """);

        run("generateConstants", "--configuration-cache", "--warning-mode=fail");

        String variant = Files.readString(generated("Variant.java"));
        assertTrue(variant.contains("public enum Variant"));
        assertTrue(variant.contains("BASE(\"\")"));
        assertTrue(variant.contains("ALPHA(\"ALPHA\")"));
        // toUpperSnakeCase: "beta-test" → BETA_TEST constant + "BETA_TEST" id
        assertTrue(variant.contains("BETA_TEST(\"BETA_TEST\")"),
                "Variant constant + id both use toUpperSnakeCase: " + variant);
        assertTrue(variant.contains("public String toString()"));
        assertTrue(variant.contains("return this.id"));

        String constants = Files.readString(generated("Constants.java"));
        assertTrue(constants.contains("public static final Variant ACTIVE_VARIANT = Variant.BASE;"),
                "ACTIVE_VARIANT defaults to BASE when activeVariant property unset: " + constants);
    }

    @Test
    void activeVariantPropertyDrivesActiveVariantInitializer() throws IOException {
        writeBuild("""
                allay {
                    variants {
                        create("ALPHA", "BETA")
                    }
                }
                """, "activeVariant=ALPHA\n");

        run("generateConstants", "--configuration-cache", "--warning-mode=fail");

        String constants = Files.readString(generated("Constants.java"));
        assertTrue(constants.contains("public static final Variant ACTIVE_VARIANT = Variant.ALPHA;"),
                "ACTIVE_VARIANT picks up activeVariant property: " + constants);
    }

    @Test
    void noConstantsAndNoVariantsProducesNoSources() throws IOException {
        writeBuild("");

        run("generateConstants", "--configuration-cache", "--warning-mode=fail");

        assertFalse(Files.exists(generated("Constants.java")),
                "no enabled state → no Constants.java generated");
        assertFalse(Files.exists(generated("Variant.java")),
                "no variants → no Variant.java generated");
    }

    @Test
    void variantsAlonePullsConstantsAlongForActiveVariant() throws IOException {
        writeBuild("""
                allay {
                    variants {
                        create("ALPHA")
                    }
                }
                """);

        run("generateConstants", "--configuration-cache", "--warning-mode=fail");

        // Variants alone shouldn't leave ACTIVE_VARIANT dangling — Constants gets generated
        // even when no user constants are declared, so the Variant reference resolves.
        assertTrue(Files.exists(generated("Constants.java")),
                "Constants.java generated when variants present even without user constants");
        assertTrue(Files.exists(generated("Variant.java")));
    }

    private Path generated(String simpleName) {
        return projectDir.toPath().resolve(GENERATED_PACKAGE_PATH + simpleName);
    }

    private BuildResult run(String... args) {
        return GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments(args)
                .withProjectDir(projectDir)
                .build();
    }

    private void writeBuild(String allayBlock) throws IOException {
        writeBuild(allayBlock, "");
    }

    private void writeBuild(String allayBlock, String extraProps) throws IOException {
        write(new File(projectDir, "settings.gradle.kts"),
                "rootProject.name = \"allay-constants-test\"\n");
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }

                """ + allayBlock);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=testmod
                mod_version=0.1.0
                minecraft_version=26.1
                loader_version=0.16.0
                """ + extraProps);
    }

    private static void write(File file, String content) throws IOException {
        try (Writer writer = new FileWriter(file)) {
            writer.write(content);
        }
    }
}
