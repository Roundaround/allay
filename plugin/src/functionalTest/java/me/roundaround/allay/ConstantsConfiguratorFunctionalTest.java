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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies {@code generateConstants} writes the right Java sources at the
 * spec-required paths, with the spec-required content. Runs the task in
 * isolation so the test stays hermetic — actually compiling the generated
 * sources would require the network-dependent game artifacts.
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
        assertTrue(content.contains("public static final String GRADLE_PLUGIN_VERSION = \""
                + System.getProperty("allay.test.expectedVersion") + "\";"),
                "GRADLE_PLUGIN_VERSION matches the version the plugin was built at: " + content);
        assertTrue(content.contains("public static final String LOADER = \"fabric\";"),
                "loader defaults to fabric and emits as an always-included String: " + content);
        assertTrue(content.contains("public static final String LOADER_VERSION = \"0.16.0\";"),
                "loader_version always-included from gradle.properties: " + content);
        assertTrue(content.contains("public static final int MAX_ITEMS = 64;"),
                "user int value emitted as primitive int: " + content);
        assertTrue(content.contains("public static final String API_URL = \"https://example.com\";"),
                "user String value emitted with @NotNull String type: " + content);
        assertTrue(content.contains("public static final boolean DEBUG = true;"));
        assertTrue(content.contains("private Constants() {}"));
        assertTrue(content.contains("@SuppressWarnings(\"unused\")"));
    }

    @Test
    void noUserConstantsProducesNoSources() throws IOException {
        // Constants generation is enabled by default (ConstantsExtension.isEnabled()
        // returns true unless explicitly disabled), so even with no user-declared
        // constants the always-included identity fields still emit Constants.java.
        writeBuild("");

        run("generateConstants", "--configuration-cache", "--warning-mode=fail");

        assertTrue(Files.exists(generated("Constants.java")),
                "default-enabled constants still emit Constants.java with identity fields");
        String content = Files.readString(generated("Constants.java"));
        assertTrue(content.contains("public static final String GROUP_ID = \"com.example\";"),
                "always-included GROUP_ID present: " + content);
        assertTrue(content.contains("public static final String MOD_ID = \"testmod\";"),
                "always-included MOD_ID present: " + content);
        assertTrue(content.contains("public static final String LOADER = \"fabric\";"),
                "per-loader Constants includes LOADER: " + content);
    }

    @Test
    void explicitClassNameOverridesDefaultOnSingleProjectConsumer() throws IOException {
        // ConstantsExtension.className is a managed Property that overrides the
        // default simple name. Single-project consumers don't
        // need this (the default "Constants" is fine for them), but the
        // surface should still work for non-umbrella projects.
        writeBuild("""
                allay {
                    constants {
                        className.set("MyConstants")
                        put("FOO", 1)
                    }
                }
                """);

        run("generateConstants", "--configuration-cache", "--warning-mode=fail");

        assertTrue(Files.exists(generated("MyConstants.java")),
                "explicit className.set drives the output filename");
        assertFalse(Files.exists(generated("Constants.java")),
                "default `Constants.java` no longer emitted");
        String content = Files.readString(generated("MyConstants.java"));
        assertTrue(content.contains("public final class MyConstants {"),
                "class declaration matches className: " + content);
        assertTrue(content.contains("private MyConstants() {}"),
                "private ctor declaration matches className: " + content);
    }

    @Test
    void umbrellaEmitsConstantsWithoutLoaderFieldsIntoSharedCommonDir() throws IOException {
        // Umbrella's generateConstants writes a shared output (constants-common
        // subdir, no LOADER / LOADER_VERSION), and each
        // loader subproject's main source set picks it up via srcDir.
        write(new File(projectDir, "settings.gradle.kts"), """
                rootProject.name = "umbrella-constants"
                include(":fabric")
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=umbrella-constants
                mod_version=0.1.0
                minecraft_version=26.1
                """);
        // Umbrella's allay { constants { put(...) } } — no loader_version,
        // so AllayPlugin.isUmbrellaProject returns true and only the
        // umbrella-mode ConstantsConfigurator runs on the root.
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }

                allay {
                    constants {
                        put("SHARED_KEY", 7)
                        put("SHARED_NAME", "umbrella-shared")
                    }
                }
                """);

        File fabric = new File(projectDir, "fabric");
        fabric.mkdirs();
        write(new File(fabric, "gradle.properties"), """
                loader=fabric
                loader_version=0.16.0
                """);
        write(new File(fabric, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }
                """);

        // Invoke both tasks explicitly. `srcDir(taskProvider)` wires the
        // umbrella's task as a dependency of the loader's compileJava (so
        // a compileJava invocation pulls the umbrella in transitively),
        // but a direct `:fabric:generateConstants` doesn't traverse that
        // graph — it only runs the named task. The test pins outputs from
        // both projects so we invoke both.
        BuildResult result = GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments(":generateConstants", ":fabric:generateConstants",
                        "--configuration-cache", "--warning-mode=fail")
                .withProjectDir(projectDir)
                .build();
        assertTrue(result.getOutput().contains("BUILD SUCCESSFUL"));

        Path umbrellaConstants = projectDir.toPath().resolve(
                "build/generated/sources/java/constants-common/com/example/umbrella/constants/generated/Constants.java");
        assertTrue(Files.exists(umbrellaConstants),
                "umbrella's Constants.java lives under constants-common: " + umbrellaConstants);
        String umbrella = Files.readString(umbrellaConstants);
        assertTrue(umbrella.contains("public final class Constants {"),
                "umbrella defaults to className=\"Constants\": " + umbrella);
        assertTrue(umbrella.contains("public static final int SHARED_KEY = 7;"));
        assertTrue(umbrella.contains("public static final String SHARED_NAME = \"umbrella-shared\";"));
        assertTrue(umbrella.contains("public static final String GROUP_ID ="),
                "umbrella still emits identity fields: " + umbrella);
        assertFalse(umbrella.contains("LOADER ="),
                "umbrella omits LOADER (loader-agnostic by construction): " + umbrella);
        assertFalse(umbrella.contains("LOADER_VERSION ="),
                "umbrella omits LOADER_VERSION (loader-agnostic by construction): " + umbrella);

        // The Fabric subproject's own generateConstants runs and emits
        // FabricConstants.java even with an empty `constants { … }` block:
        // constants generation is enabled by default, so the always-included
        // identity fields plus the per-loader LOADER / LOADER_VERSION pair
        // still get written.
        Path fabricConstants = fabric.toPath().resolve(
                "build/generated/sources/java/constants/com/example/umbrella/constants/generated/FabricConstants.java");
        assertTrue(Files.exists(fabricConstants),
                "per-loader subproject emits FabricConstants.java by default: " + fabricConstants);
        String fabricContent = Files.readString(fabricConstants);
        assertTrue(fabricContent.contains("public final class FabricConstants {"),
                "per-loader class name defaults to {LoaderPascalCase}Constants: " + fabricContent);
        assertTrue(fabricContent.contains("public static final String LOADER = \"fabric\";"),
                "per-loader FabricConstants carries LOADER: " + fabricContent);
        assertTrue(fabricContent.contains("public static final String LOADER_VERSION = \"0.16.0\";"),
                "per-loader FabricConstants carries LOADER_VERSION: " + fabricContent);
        assertTrue(fabricContent.contains("public static final String GROUP_ID ="),
                "per-loader FabricConstants carries identity fields: " + fabricContent);
    }

    @Test
    void perLoaderUnderUmbrellaUsesLoaderPascalCaseClassName() throws IOException {
        // Per-loader subproject under an umbrella defaults className to
        // "{LoaderPascalCase}Constants" so the umbrella's
        // Constants and each loader's variant land in different files
        // within the shared `generated` package.
        write(new File(projectDir, "settings.gradle.kts"), """
                rootProject.name = "umbrella-per-loader"
                include(":fabric")
                include(":neoforge")
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=umbrella-per-loader
                mod_version=0.1.0
                minecraft_version=26.1
                """);
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }

                allay {
                    constants {
                        put("SHARED", 1)
                    }
                }
                """);

        for (String loader : new String[]{"fabric", "neoforge"}) {
            File subproject = new File(projectDir, loader);
            subproject.mkdirs();
            String loaderVersion = "fabric".equals(loader) ? "0.16.0" : "26.1.2.41-beta";
            write(new File(subproject, "gradle.properties"), """
                    loader=%s
                    loader_version=%s
                    """.formatted(loader, loaderVersion));
            write(new File(subproject, "build.gradle.kts"), """
                    plugins {
                        id("me.roundaround.allay")
                    }

                    allay {
                        constants {
                            put("LOCAL_%s", true)
                        }
                    }
                    """.formatted(loader.toUpperCase()));
        }

        GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments(":fabric:generateConstants", ":neoforge:generateConstants",
                        "--configuration-cache", "--warning-mode=fail")
                .withProjectDir(projectDir)
                .build();

        Path fabricConstants = projectDir.toPath().resolve(
                "fabric/build/generated/sources/java/constants/com/example/umbrella/per/loader/generated/FabricConstants.java");
        Path neoforgeConstants = projectDir.toPath().resolve(
                "neoforge/build/generated/sources/java/constants/com/example/umbrella/per/loader/generated/NeoForgeConstants.java");

        assertTrue(Files.exists(fabricConstants),
                "Fabric subproject uses FabricConstants by default: " + fabricConstants);
        assertTrue(Files.exists(neoforgeConstants),
                "NeoForge subproject's PascalCase preserves the F: " + neoforgeConstants);

        String fabric = Files.readString(fabricConstants);
        assertTrue(fabric.contains("public final class FabricConstants {"));
        assertTrue(fabric.contains("public static final String LOADER = \"fabric\";"),
                "per-loader still emits LOADER / LOADER_VERSION: " + fabric);
        assertTrue(fabric.contains("public static final String LOADER_VERSION = \"0.16.0\";"));
        assertTrue(fabric.contains("public static final boolean LOCAL_FABRIC = true;"));
        assertFalse(fabric.contains("SHARED ="),
                "per-loader file does NOT replicate the umbrella's SHARED constant: " + fabric);

        String neoforge = Files.readString(neoforgeConstants);
        assertTrue(neoforge.contains("public final class NeoForgeConstants {"),
                "NeoForge class name preserves brand F capitalization: " + neoforge);
        assertTrue(neoforge.contains("public static final String LOADER = \"neoforge\";"));
        assertTrue(neoforge.contains("public static final boolean LOCAL_NEOFORGE = true;"));
    }

    @Test
    void perLoaderClassNameClashWithUmbrellaFailsWithActionableMessage() throws IOException {
        // If a consumer overrides both umbrella and loader className to the
        // same value, the loader's generateConstants
        // fails at task time with a message that names both project
        // paths and tells the user how to fix it. Naming-clash check is
        // at task time — not config time — so it stays cc-friendly and
        // doesn't traverse parent extension state at apply.
        write(new File(projectDir, "settings.gradle.kts"), """
                rootProject.name = "umbrella-clash"
                include(":fabric")
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=umbrella-clash
                mod_version=0.1.0
                minecraft_version=26.1
                """);
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }

                allay {
                    constants {
                        className.set("SharedName")
                        put("X", 1)
                    }
                }
                """);

        File fabric = new File(projectDir, "fabric");
        fabric.mkdirs();
        write(new File(fabric, "gradle.properties"), """
                loader=fabric
                loader_version=0.16.0
                """);
        write(new File(fabric, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }

                allay {
                    constants {
                        className.set("SharedName")
                        put("Y", 2)
                    }
                }
                """);

        BuildResult result = GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments(":fabric:generateConstants", "--warning-mode=fail")
                .withProjectDir(projectDir)
                .buildAndFail();
        String out = result.getOutput();
        assertTrue(out.contains("SharedName"),
                "Error names the colliding className: " + out);
        assertTrue(out.contains(":fabric"),
                "Error names the loader subproject path: " + out);
        assertTrue(out.contains("className.set"),
                "Error tells the user how to fix the collision: " + out);
    }

    @Test
    void perLoaderClassNameDoesNotClashWithUmbrellaUnderDefaults() throws IOException {
        // Default-name guard: under the documented defaults, umbrella →
        // "Constants" and loader → "{Loader}Constants" never
        // collide. Pin the contract — only an explicit className.set on
        // both can produce the clash error.
        write(new File(projectDir, "settings.gradle.kts"), """
                rootProject.name = "umbrella-defaults"
                include(":fabric")
                """);
        write(new File(projectDir, "gradle.properties"), """
                group_id=com.example
                mod_id=umbrella-defaults
                mod_version=0.1.0
                minecraft_version=26.1
                """);
        write(new File(projectDir, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }

                allay {
                    constants {
                        put("X", 1)
                    }
                }
                """);

        File fabric = new File(projectDir, "fabric");
        fabric.mkdirs();
        write(new File(fabric, "gradle.properties"), """
                loader=fabric
                loader_version=0.16.0
                """);
        write(new File(fabric, "build.gradle.kts"), """
                plugins {
                    id("me.roundaround.allay")
                }

                allay {
                    constants {
                        put("Y", 2)
                    }
                }
                """);

        BuildResult result = GradleRunner.create()
                .forwardOutput()
                .withPluginClasspath()
                .withArguments(":fabric:generateConstants", "--warning-mode=fail")
                .withProjectDir(projectDir)
                .build();
        assertEquals(org.gradle.testkit.runner.TaskOutcome.SUCCESS,
                result.task(":fabric:generateConstants").getOutcome());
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
