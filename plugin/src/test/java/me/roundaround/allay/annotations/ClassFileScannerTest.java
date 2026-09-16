package me.roundaround.allay.annotations;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static me.roundaround.allay.annotations.TestClassFactory.classWithBothMainEntrypointAndNeoForgeMod;
import static me.roundaround.allay.annotations.TestClassFactory.classWithFabricEnvironment;
import static me.roundaround.allay.annotations.TestClassFactory.classWithFieldEntrypoint;
import static me.roundaround.allay.annotations.TestClassFactory.classWithForgeMod;
import static me.roundaround.allay.annotations.TestClassFactory.classWithForgeOnlyIn;
import static me.roundaround.allay.annotations.TestClassFactory.classWithMethodEntrypoint;
import static me.roundaround.allay.annotations.TestClassFactory.classWithNeoForgeMod;
import static me.roundaround.allay.annotations.TestClassFactory.classWithNeoForgeOnlyIn;
import static me.roundaround.allay.annotations.TestClassFactory.classWithTypeEntrypoint;
import static me.roundaround.allay.annotations.TestClassFactory.dataGenClass;
import static me.roundaround.allay.annotations.TestClassFactory.integrationGameTestClass;
import static me.roundaround.allay.annotations.TestClassFactory.gameTestClass;
import static me.roundaround.allay.annotations.TestClassFactory.injectedInterface;
import static me.roundaround.allay.annotations.TestClassFactory.internal;
import static me.roundaround.allay.annotations.TestClassFactory.mixinClass;
import static me.roundaround.allay.annotations.TestClassFactory.mixinClassWithStringTargets;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClassFileScannerTest {

    @TempDir
    Path tempDir;

    @Test
    void typeEntrypointRecordsClassFqn() throws IOException {
        Path classes = writeClasses(
                "com.example.MyMod", classWithTypeEntrypoint("com.example.MyMod", "main"));

        ScanResult result = scan(classes);
        assertEquals(List.of("com.example.MyMod"), result.entrypoints().get("main"));
    }

    @Test
    void methodEntrypointUsesDoubleColonReference() throws IOException {
        Path classes = writeClasses(
                "com.example.Entries",
                classWithMethodEntrypoint("com.example.Entries", "clientInit", "client"));

        ScanResult result = scan(classes);
        assertEquals(List.of("com.example.Entries::clientInit"), result.entrypoints().get("client"));
    }

    @Test
    void fieldEntrypointUsesDoubleColonReference() throws IOException {
        Path classes = writeClasses(
                "com.example.Entries",
                classWithFieldEntrypoint("com.example.Entries", "MOD_MENU_API", "modmenu"));

        ScanResult result = scan(classes);
        assertEquals(List.of("com.example.Entries::MOD_MENU_API"), result.entrypoints().get("modmenu"));
    }

    @Test
    void multipleEntrypointsOnSameTypeAccumulate() throws IOException {
        Path classes = writeClasses(
                "com.example.A", classWithTypeEntrypoint("com.example.A", "main"),
                "com.example.B", classWithTypeEntrypoint("com.example.B", "main"),
                "com.example.C", classWithTypeEntrypoint("com.example.C", "client"));

        ScanResult result = scan(classes);
        assertEquals(List.of("com.example.A", "com.example.B"), result.entrypoints().get("main"));
        assertEquals(List.of("com.example.C"), result.entrypoints().get("client"));
    }

    @Test
    void mixinClassTargetsRecordedAsFqns() throws IOException {
        Path classes = writeClasses(
                "com.example.PlayerMixin",
                mixinClass("com.example.PlayerMixin", "net.minecraft.world.entity.player.Player"));

        ScanResult result = scan(classes);
        ScanResult.MixinInfo info = result.mixins().get("com.example.PlayerMixin");
        assertEquals(List.of("net.minecraft.world.entity.player.Player"), info.targets());
        assertEquals("mixins", info.env(), "no override and no game scan → defaults to common");
    }

    @Test
    void mixinStringTargetsTakenVerbatim() throws IOException {
        Path classes = writeClasses(
                "com.example.MysteryMixin",
                mixinClassWithStringTargets(
                        "com.example.MysteryMixin",
                        new String[0],
                        new String[]{"net.minecraft.SomethingObfuscated"}));

        ScanResult result = scan(classes);
        assertEquals(List.of("net.minecraft.SomethingObfuscated"),
                result.mixins().get("com.example.MysteryMixin").targets());
    }

    @Test
    void mixinInnerClassTargetCollapsesToOuter() throws IOException {
        // ASM Type for "net.minecraft.client.gui.Gui$RenderState" — the scanner should drop $RenderState.
        Path classes = writeClasses(
                "com.example.GuiInnerMixin",
                mixinClass("com.example.GuiInnerMixin", "net.minecraft.client.gui.Gui$RenderState"));

        ScanResult result = scan(classes);
        assertEquals(List.of("net.minecraft.client.gui.Gui"),
                result.mixins().get("com.example.GuiInnerMixin").targets(),
                "inner class target collapses to outer");
    }

    @Test
    void mixinEnvOverrideWinsOverDefault() throws IOException {
        Path classes = writeClasses(
                "com.example.ClientOnlyMixin",
                mixinClass("com.example.ClientOnlyMixin",
                        new String[0], true, "CLIENT",
                        "net.minecraft.client.Minecraft"));

        ScanResult result = scan(classes);
        assertEquals("client", result.mixins().get("com.example.ClientOnlyMixin").env());
    }

    @Test
    void mixinEnvServerOverride() throws IOException {
        Path classes = writeClasses(
                "com.example.ServerMixin",
                mixinClass("com.example.ServerMixin",
                        new String[0], true, "SERVER",
                        "net.minecraft.server.MinecraftServer"));

        ScanResult result = scan(classes);
        assertEquals("server", result.mixins().get("com.example.ServerMixin").env());
    }

    @Test
    void injectedInterfaceResolvesTargetsViaImplementingMixins() throws IOException {
        Path classes = writeClasses(
                "com.example.HasCustomName", injectedInterface("com.example.HasCustomName"),
                "com.example.PlayerMixin", mixinClass(
                        "com.example.PlayerMixin",
                        new String[]{"com.example.HasCustomName"},
                        false, null,
                        "net.minecraft.world.entity.player.Player"),
                "com.example.ArmorStandMixin", mixinClass(
                        "com.example.ArmorStandMixin",
                        new String[]{"com.example.HasCustomName"},
                        false, null,
                        "net.minecraft.world.entity.decoration.ArmorStand"));

        ScanResult result = scan(classes);
        List<String> targets = result.injectedInterfaces().get("com.example.HasCustomName");
        assertTrue(targets.contains("net.minecraft.world.entity.player.Player"));
        assertTrue(targets.contains("net.minecraft.world.entity.decoration.ArmorStand"));
        assertEquals(2, targets.size());
    }

    @Test
    void injectedInterfaceWithoutImplementingMixinIsOmitted() throws IOException {
        Path classes = writeClasses(
                "com.example.OrphanInterface", injectedInterface("com.example.OrphanInterface"));

        ScanResult result = scan(classes);
        assertFalse(result.injectedInterfaces().containsKey("com.example.OrphanInterface"),
                "interfaces with no implementing mixin produce no entry");
    }

    @Test
    void dataGenRecordsProviderFqnsAndDoesNotFoldIntoEntrypointsOrMixins() throws IOException {
        Path classes = writeClasses(
                "com.example.RecipeGen", dataGenClass("com.example.RecipeGen"),
                "com.example.LootGen", dataGenClass("com.example.LootGen"));

        ScanResult result = scan(classes);
        assertEquals(List.of("com.example.LootGen", "com.example.RecipeGen"),
                result.datagenProviders(),
                "@DataGen classes recorded in sorted scan order, not filesystem order");
        assertTrue(result.entrypoints().isEmpty(),
                "@DataGen must NOT fold into the entrypoint buckets");
        assertTrue(result.mixins().isEmpty(),
                "@DataGen must NOT register as a mixin");
        assertTrue(result.injectedInterfaces().isEmpty(),
                "@DataGen must NOT register as an injected interface");
    }

    @Test
    void gameTestMarkersRecordSideAndFocusSkipWithoutFolding() throws IOException {
        Path classes = writeClasses(
                "com.example.PlainClient", gameTestClass("com.example.PlainClient", true, false, false),
                "com.example.FocusClient", gameTestClass("com.example.FocusClient", true, true, false),
                "com.example.SkipClient", gameTestClass("com.example.SkipClient", true, false, true),
                "com.example.ServerHolder", gameTestClass("com.example.ServerHolder", false, false, false),
                "com.example.Integration", integrationGameTestClass("com.example.Integration"));

        ScanResult result = scan(classes);

        // Side membership (scan/walk order isn't guaranteed across filesystems,
        // so compare as sets — order is covered by the @DataGen test).
        assertEquals(
                Set.of("com.example.PlainClient", "com.example.FocusClient", "com.example.SkipClient"),
                Set.copyOf(result.clientGameTests()), "@ClientGameTest classes recorded");
        assertEquals(Set.of("com.example.ServerHolder"),
                Set.copyOf(result.serverGameTests()), "@ServerGameTest holder recorded");
        // @IntegrationGameTest is its own bucket — never folded into the client list.
        assertEquals(Set.of("com.example.Integration"),
                Set.copyOf(result.integrationGameTests()), "@IntegrationGameTest classes recorded");
        // @Only / @Disabled are side-agnostic subsets.
        assertEquals(List.of("com.example.FocusClient"), result.onlyGameTests(), "@Only recorded");
        assertEquals(List.of("com.example.SkipClient"), result.disabledGameTests(), "@Disabled recorded");
        // Like @DataGen, none of these fold into the manifest-driving buckets.
        assertTrue(result.entrypoints().isEmpty(), "game-test markers must NOT fold into entrypoints");
        assertTrue(result.mixins().isEmpty(), "game-test markers must NOT register as a mixin");
        assertTrue(result.injectedInterfaces().isEmpty(),
                "game-test markers must NOT register as an injected interface");
    }

    @Test
    void neoforgeModRecordsValueAndFoldsIntoMainEntrypoint() throws IOException {
        Path classes = writeClasses(
                "com.example.NeoForgeMod", classWithNeoForgeMod("com.example.NeoForgeMod", "examplemod"));

        ScanResult result = scan(classes);
        assertEquals(Map.of("com.example.NeoForgeMod", "examplemod"), result.modAnnotations());
        assertEquals(List.of("com.example.NeoForgeMod"), result.entrypoints().get("main"),
                "@Mod folds into the main bucket so processAnnotations reporting matches the Fabric path");
    }

    @Test
    void forgeModRecognizedTheSameWay() throws IOException {
        Path classes = writeClasses(
                "com.example.ForgeMod", classWithForgeMod("com.example.ForgeMod", "examplemod"));

        ScanResult result = scan(classes);
        assertEquals(Map.of("com.example.ForgeMod", "examplemod"), result.modAnnotations());
        assertEquals(List.of("com.example.ForgeMod"), result.entrypoints().get("main"));
    }

    @Test
    void modAnnotationDoesNotDoubleCountWithExplicitMainEntrypoint() throws IOException {
        // A consumer who keeps both annotations on the same class shouldn't
        // see the FQN appear twice in the main bucket — the fold checks
        // for membership before adding.
        Path classes = writeClasses(
                "com.example.NeoForgeMod",
                classWithBothMainEntrypointAndNeoForgeMod("com.example.NeoForgeMod", "examplemod"));

        ScanResult result = scan(classes);
        assertEquals(List.of("com.example.NeoForgeMod"), result.entrypoints().get("main"));
        assertEquals(Map.of("com.example.NeoForgeMod", "examplemod"), result.modAnnotations());
    }

    @Test
    void scansJarFile() throws IOException {
        Path jar = tempDir.resolve("test.jar");
        try (OutputStream os = Files.newOutputStream(jar);
             JarOutputStream jos = new JarOutputStream(os)) {
            byte[] bytes = classWithTypeEntrypoint("com.example.JarMod", "main");
            jos.putNextEntry(new JarEntry(internal("com.example.JarMod") + ".class"));
            jos.write(bytes);
            jos.closeEntry();
        }

        ClassFileScanner scanner = new ClassFileScanner();
        scanner.scan(jar);
        ScanResult result = scanner.build();
        assertEquals(List.of("com.example.JarMod"), result.entrypoints().get("main"));
    }

    @Test
    void multipleScansAccumulateIntoOneResult() throws IOException {
        Path projectClasses = writeClasses(
                "com.example.Mod", classWithTypeEntrypoint("com.example.Mod", "main"));

        Path libraryJar = tempDir.resolve("library.jar");
        try (OutputStream os = Files.newOutputStream(libraryJar);
             JarOutputStream jos = new JarOutputStream(os)) {
            byte[] bytes = mixinClass("com.example.lib.SharedMixin",
                    "net.minecraft.world.level.Level");
            jos.putNextEntry(new JarEntry(internal("com.example.lib.SharedMixin") + ".class"));
            jos.write(bytes);
            jos.closeEntry();
        }

        ClassFileScanner scanner = new ClassFileScanner();
        scanner.scan(projectClasses);
        scanner.scan(libraryJar);
        ScanResult result = scanner.build();

        assertEquals(List.of("com.example.Mod"), result.entrypoints().get("main"));
        assertTrue(result.mixins().containsKey("com.example.lib.SharedMixin"),
                "library mixins fold into the same scan result");
    }

    // ----- game-class env refinement -----

    @Test
    void buildWithGameLookupRefinesMixinEnvWhenAllTargetsAgree() throws IOException {
        Path classes = writeClasses(
                "com.example.ClientGuiMixin",
                mixinClass("com.example.ClientGuiMixin",
                        "net.minecraft.client.gui.Gui"));

        ClassFileScanner scanner = new ClassFileScanner();
        scanner.scan(classes);
        ScanResult result = scanner.build(target ->
                target.equals("net.minecraft.client.gui.Gui") ? "client" : null);

        assertEquals("client", result.mixins().get("com.example.ClientGuiMixin").env(),
                "all targets agree on client → mixin env = client");
    }

    @Test
    void buildWithGameLookupFallsBackToCommonWhenTargetsDisagree() throws IOException {
        Path classes = writeClasses(
                "com.example.MixedMixin",
                mixinClass("com.example.MixedMixin",
                        "net.minecraft.client.gui.Gui",
                        "net.minecraft.server.MinecraftServer"));

        Map<String, String> lookup = Map.of(
                "net.minecraft.client.gui.Gui", "client",
                "net.minecraft.server.MinecraftServer", "server");

        ClassFileScanner scanner = new ClassFileScanner();
        scanner.scan(classes);
        ScanResult result = scanner.build(lookup::get);

        assertEquals("mixins", result.mixins().get("com.example.MixedMixin").env(),
                "targets disagree → mixin env = common (the safe default)");
    }

    @Test
    void buildWithGameLookupFallsBackToCommonWhenAnyTargetUnknown() throws IOException {
        // One target has a recorded env, the other has none — consensus rule
        // requires *every* target to be classified, so we fall back to common.
        Path classes = writeClasses(
                "com.example.PartialMixin",
                mixinClass("com.example.PartialMixin",
                        "net.minecraft.client.gui.Gui",
                        "net.minecraft.world.level.Level"));

        Map<String, String> lookup = Map.of("net.minecraft.client.gui.Gui", "client");

        ClassFileScanner scanner = new ClassFileScanner();
        scanner.scan(classes);
        ScanResult result = scanner.build(lookup::get);

        assertEquals("mixins", result.mixins().get("com.example.PartialMixin").env(),
                "any unannotated target collapses to common");
    }

    @Test
    void buildWithGameLookupRespectsExplicitMixinEnvOverride() throws IOException {
        // The mixin says client; the (synthetic) game JAR says server. The
        // explicit override must win — that's the documented priority order.
        Path classes = writeClasses(
                "com.example.ExplicitClientMixin",
                mixinClass("com.example.ExplicitClientMixin",
                        new String[0], true, "CLIENT",
                        "net.minecraft.server.MinecraftServer"));

        ClassFileScanner scanner = new ClassFileScanner();
        scanner.scan(classes);
        ScanResult result = scanner.build(t -> "server");

        assertEquals("client", result.mixins().get("com.example.ExplicitClientMixin").env(),
                "explicit @MixinEnv beats game-class consensus");
    }

    @Test
    void scanGameClassesForEnvReadsFabricEnvironmentClient() throws IOException {
        Path jar = writeJar(
                "net.minecraft.client.gui.Gui",
                classWithFabricEnvironment("net.minecraft.client.gui.Gui", "CLIENT"));

        Map<String, String> env = ClassFileScanner.scanGameClassesForEnv(
                jar, Set.of("net.minecraft.client.gui.Gui"));

        assertEquals("client", env.get("net.minecraft.client.gui.Gui"));
    }

    @Test
    void scanGameClassesForEnvReadsFabricEnvironmentServer() throws IOException {
        Path jar = writeJar(
                "net.minecraft.server.MinecraftServer",
                classWithFabricEnvironment("net.minecraft.server.MinecraftServer", "SERVER"));

        Map<String, String> env = ClassFileScanner.scanGameClassesForEnv(
                jar, Set.of("net.minecraft.server.MinecraftServer"));

        assertEquals("server", env.get("net.minecraft.server.MinecraftServer"));
    }

    @Test
    void scanGameClassesForEnvReadsNeoForgeOnlyInClient() throws IOException {
        Path jar = writeJar(
                "net.minecraft.client.gui.Gui",
                classWithNeoForgeOnlyIn("net.minecraft.client.gui.Gui", "CLIENT"));

        Map<String, String> env = ClassFileScanner.scanGameClassesForEnv(
                jar, Set.of("net.minecraft.client.gui.Gui"));

        assertEquals("client", env.get("net.minecraft.client.gui.Gui"));
    }

    @Test
    void scanGameClassesForEnvReadsNeoForgeOnlyInDedicatedServer() throws IOException {
        // NeoForge / Forge use Dist.DEDICATED_SERVER where Fabric uses
        // EnvType.SERVER — both map to Allay's "server" canonical string.
        Path jar = writeJar(
                "net.minecraft.server.MinecraftServer",
                classWithNeoForgeOnlyIn("net.minecraft.server.MinecraftServer", "DEDICATED_SERVER"));

        Map<String, String> env = ClassFileScanner.scanGameClassesForEnv(
                jar, Set.of("net.minecraft.server.MinecraftServer"));

        assertEquals("server", env.get("net.minecraft.server.MinecraftServer"),
                "Dist.DEDICATED_SERVER normalizes to the same \"server\" string EnvType.SERVER produces");
    }

    @Test
    void scanGameClassesForEnvReadsForgeOnlyIn() throws IOException {
        // Forge's @OnlyIn lives at a different package than NeoForge's. Same
        // shape; the scanner just dispatches on the descriptor.
        Path jar = writeJar(
                "net.minecraft.client.gui.Gui",
                classWithForgeOnlyIn("net.minecraft.client.gui.Gui", "CLIENT"));

        Map<String, String> env = ClassFileScanner.scanGameClassesForEnv(
                jar, Set.of("net.minecraft.client.gui.Gui"));

        assertEquals("client", env.get("net.minecraft.client.gui.Gui"));
    }

    @Test
    void scanGameClassesForEnvOmitsTargetsWithNoAnnotation() throws IOException {
        // The class is in the JAR but bears no @Environment / @OnlyIn —
        // matches the raw Mojang JAR Allay's fetchGameJars downloads today.
        // The result map intentionally omits it; consensus rule then collapses
        // any consuming mixin to common.
        Path jar = writeJar(
                "net.minecraft.world.level.Level",
                classWithTypeEntrypoint("net.minecraft.world.level.Level", "main"));

        Map<String, String> env = ClassFileScanner.scanGameClassesForEnv(
                jar, Set.of("net.minecraft.world.level.Level"));

        assertTrue(env.isEmpty(),
                "unannotated target absent from result, not mapped to a placeholder env: " + env);
    }

    @Test
    void scanGameClassesForEnvOmitsClassesNotInJar() throws IOException {
        // Target asked for, but not present in the JAR — same outcome: absent
        // from result. Guards against silent false positives when a mixin
        // targets a class the resolved JAR doesn't ship.
        Path jar = writeJar(
                "net.minecraft.client.gui.Gui",
                classWithFabricEnvironment("net.minecraft.client.gui.Gui", "CLIENT"));

        Map<String, String> env = ClassFileScanner.scanGameClassesForEnv(
                jar, Set.of("net.minecraft.unknown.Missing"));

        assertTrue(env.isEmpty());
    }

    @Test
    void scanGameClassesForEnvSkipsEntriesOutsideTargetSet() throws IOException {
        // The JAR contains two classes; only one is in the requested target
        // set. The scanner visits only that one. The other is invisible to the
        // result regardless of its annotations.
        Path jar = tempDir.resolve("game-with-two.jar");
        try (OutputStream os = Files.newOutputStream(jar);
             JarOutputStream jos = new JarOutputStream(os)) {
            writeJarEntry(jos, "net.minecraft.client.gui.Gui",
                    classWithFabricEnvironment("net.minecraft.client.gui.Gui", "CLIENT"));
            writeJarEntry(jos, "net.minecraft.server.MinecraftServer",
                    classWithFabricEnvironment("net.minecraft.server.MinecraftServer", "SERVER"));
        }

        Map<String, String> env = ClassFileScanner.scanGameClassesForEnv(
                jar, Set.of("net.minecraft.client.gui.Gui"));

        assertEquals(Map.of("net.minecraft.client.gui.Gui", "client"), new HashMap<>(env),
                "narrowing keeps the result set tight; non-target entries don't surface");
    }

    @Test
    void scanGameClassesForEnvIsNoopForEmptyTargetSet() throws IOException {
        Path jar = writeJar(
                "net.minecraft.client.gui.Gui",
                classWithFabricEnvironment("net.minecraft.client.gui.Gui", "CLIENT"));

        Map<String, String> env = ClassFileScanner.scanGameClassesForEnv(jar, Set.of());

        assertTrue(env.isEmpty(),
                "no targets requested → no JAR walk happens, empty result");
    }

    @Test
    void getMixinTargetsReturnsUnionAcrossMixins() throws IOException {
        Path classes = writeClasses(
                "com.example.PlayerMixin", mixinClass("com.example.PlayerMixin",
                        "net.minecraft.world.entity.player.Player"),
                "com.example.GuiMixin", mixinClass("com.example.GuiMixin",
                        "net.minecraft.client.gui.Gui",
                        "net.minecraft.client.gui.Font"));

        ClassFileScanner scanner = new ClassFileScanner();
        scanner.scan(classes);

        Set<String> targets = scanner.getMixinTargets();
        assertEquals(3, targets.size());
        assertTrue(targets.contains("net.minecraft.world.entity.player.Player"));
        assertTrue(targets.contains("net.minecraft.client.gui.Gui"));
        assertTrue(targets.contains("net.minecraft.client.gui.Font"));
    }

    private Path writeJar(String fqn, byte[] bytes) throws IOException {
        Path jar = tempDir.resolve("game-" + System.nanoTime() + ".jar");
        try (OutputStream os = Files.newOutputStream(jar);
             JarOutputStream jos = new JarOutputStream(os)) {
            writeJarEntry(jos, fqn, bytes);
        }
        return jar;
    }

    private static void writeJarEntry(JarOutputStream jos, String fqn, byte[] bytes) throws IOException {
        jos.putNextEntry(new JarEntry(internal(fqn) + ".class"));
        jos.write(bytes);
        jos.closeEntry();
    }

    @Test
    void readsJava25ClassFile() throws IOException {
        // Allay's documented default is java_version=25. The
        // bundled ASM must read class files emitted by JDK 25 (major 69) —
        // anything else breaks every consumer running on the documented
        // configuration. Synthesize a minimal Java-25-major-version class
        // and run it through the scanner. The patch synthesis only changes
        // the major-version short — the rest of the bytecode is whatever
        // TestClassFactory's V17 emits, which is shape-compatible.
        byte[] v17 = classWithTypeEntrypoint("com.example.Mod", "main");
        byte[] v25 = patchClassFileMajor(v17, 69);

        Path classes = Files.createTempDirectory(tempDir, "v25-classes-");
        Path file = classes.resolve(internal("com.example.Mod") + ".class");
        Files.createDirectories(file.getParent());
        Files.write(file, v25);

        ScanResult result = scan(classes);
        assertEquals(List.of("com.example.Mod"), result.entrypoints().get("main"),
                "Java 25 class file (major 69) read cleanly by the bundled ASM");
    }

    @Test
    void unsupportedClassFileVersionGivesActionableMessage() throws IOException {
        // Forward-version smoke: when a future JDK ships before Allay's ASM
        // bumps to match, the scanner should fail with a message that names
        // the major version + the corresponding Java release + the file
        // (libs.versions.toml) where the bump lands. ASM 9.8 supports up to
        // major 69 (Java 25), so major 99 is comfortably ahead of any real
        // JDK release for the next decade.
        byte[] futureBytes = patchClassFileMajor(
                classWithTypeEntrypoint("com.example.Mod", "main"), 99);

        Path classes = Files.createTempDirectory(tempDir, "future-classes-");
        Path file = classes.resolve(internal("com.example.Mod") + ".class");
        Files.createDirectories(file.getParent());
        Files.write(file, futureBytes);

        IllegalStateException ex = org.junit.jupiter.api.Assertions.assertThrows(
                IllegalStateException.class, () -> scan(classes));
        assertTrue(ex.getMessage().contains("major version 99"),
                "Failure cites the encountered major version: " + ex.getMessage());
        assertTrue(ex.getMessage().contains("Java 55"),
                "Failure translates to the corresponding Java release (99 - 44 = 55): " + ex.getMessage());
        assertTrue(ex.getMessage().contains("libs.versions.toml"),
                "Failure points at the file where the ASM bump lands: " + ex.getMessage());
    }

    /**
     * Patch the major-version short in a class file to {@code targetMajor}.
     * Bytes 6-7 of every class file are the major version. Used by the
     * Java-25 + future-version scanner tests so we don't have to ship
     * pre-built class files at every JDK version.
     */
    private static byte[] patchClassFileMajor(byte[] classBytes, int targetMajor) {
        byte[] patched = classBytes.clone();
        patched[6] = (byte) ((targetMajor >>> 8) & 0xFF);
        patched[7] = (byte) (targetMajor & 0xFF);
        return patched;
    }

    /** Write each (fqn, bytecode) pair into a fresh classes/ directory tree. */
    private Path writeClasses(Object... pairs) throws IOException {
        Path dir = Files.createTempDirectory(tempDir, "classes-");
        for (int i = 0; i < pairs.length; i += 2) {
            String fqn = (String) pairs[i];
            byte[] bytes = (byte[]) pairs[i + 1];
            Path file = dir.resolve(internal(fqn) + ".class");
            Files.createDirectories(file.getParent());
            Files.write(file, bytes);
        }
        return dir;
    }

    private ScanResult scan(Path source) throws IOException {
        ClassFileScanner scanner = new ClassFileScanner();
        scanner.scan(source);
        return scanner.build();
    }
}
