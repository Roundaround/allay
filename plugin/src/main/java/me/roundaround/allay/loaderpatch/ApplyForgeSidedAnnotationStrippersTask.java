package me.roundaround.allay.loaderpatch;

import org.gradle.api.DefaultTask;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * AL-046 Phase 3.6 (SPEC §5.20.3): apply Forge's "side annotation
 * strippers" to the merged Mojang client+server jar before binpatches.
 *
 * <h2>Why this is needed (Forge only)</h2>
 *
 * Forge's userdev jar ships a {@code sass} array of {@code .sas}
 * files (Side Annotation Stripper configs) listing classes whose
 * sidedness annotations Forge wants stripped. NFRT runs this BEFORE
 * applying Forge's binpatches, and Forge's binpatches were generated
 * against SAS-transformed bytecode — skip the step and binpatches
 * checksum-mismatch with errors like
 * {@code Patch expected ... to have the checksum 4f97df71 but it was b64ddb41}.
 *
 * <p>NeoForge's userdev config.json omits the {@code sass} field
 * entirely. The task self-no-ops when its SAS-file directory is
 * empty (jar copy through), so the Forge-only nature is data-driven
 * rather than configurator-gated.
 *
 * <h2>What gets stripped</h2>
 *
 * The {@code @net.neoforged.api.distmarker.OnlyIn} annotation that
 * installertools' {@code PROCESS_MINECRAFT_JAR} step (see
 * {@link me.roundaround.allay.game.MergeMinecraftJarsTask}) stamps
 * onto client-only / server-only classes when merging. For each
 * class in the SAS list, the entire annotation is removed (the
 * current SAS file shape only lists whole-class entries; method/
 * field-level granularity is parsed and deferred — see
 * {@link SidedAnnotationStripperParser}).
 *
 * <h2>In-house implementation, not mergetool</h2>
 *
 * NFRT calls {@code net.minecraftforge:mergetool:1.1.7:fatjar}
 * {@code --strip} for this step. That artifact's bundled ASM doesn't
 * understand Java 25 class file version 69, so it explodes on modern
 * MC bytecode with {@code IllegalArgumentException: Unsupported class
 * file major version 69}. Mergetool 1.1.7 hasn't been refreshed for
 * the modern Java cadence — NeoForge doesn't run it (no {@code sass}
 * field) so the bitrot went unnoticed. Allay's own ASM 9.8 supports
 * Java 25; we implement the transformation in-house rather than
 * forking mergetool or pinning a hypothetical newer release.
 */
public abstract class ApplyForgeSidedAnnotationStrippersTask extends DefaultTask {

    /**
     * Descriptor of the side-annotation NFRT's installertools merge
     * step stamps onto sided classes. Both Forge and NeoForge userdev
     * tooling expect this descriptor (NeoForge inherited the
     * {@code net.neoforged.api.distmarker} namespace from the
     * NeoForged fork; Forge's modern releases use the same).
     */
    private static final String ONLYIN_DESCRIPTOR = "Lnet/neoforged/api/distmarker/OnlyIn;";

    public ApplyForgeSidedAnnotationStrippersTask() {
        setGroup("Allay");
        setDescription(
                "Strip @OnlyIn annotations from classes listed in the loader's .sas files. "
                        + "AL-046 / SPEC §5.20.3 Phase 3.6 (Forge-only; no-op for NeoForge).");
    }

    /** Merged client+server jar from {@link me.roundaround.allay.game.MergeMinecraftJarsTask}. */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getInputJar();

    /**
     * Directory of extracted {@code .sas} files from
     * {@link ExtractForgeSidedAnnotationStrippersTask}. Empty
     * directory means no SAS configured — fast-path to a jar copy.
     */
    @InputDirectory
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract DirectoryProperty getSasDirectory();

    /**
     * When {@code true}, strip {@code @OnlyIn} from EVERY class in
     * the input jar, not just SAS-listed ones. Forge mode.
     *
     * <p>NFRT's Forge pipeline merges via
     * {@code net.minecraftforge:mergetool:1.2.5:fatjar} with
     * {@code --inject false} (mergetool's annotation-injection
     * disabled), producing a joined jar with no {@code @OnlyIn}
     * annotations anywhere. Forge's binpatches are generated against
     * that no-annotations baseline. Our pipeline uses installertools
     * {@code PROCESS_MINECRAFT_JAR} (which stamps {@code @OnlyIn} on
     * client-only / server-only classes) — to reach the same
     * binpatch baseline without swapping merge tools we strip
     * {@code @OnlyIn} from every class for Forge subprojects.
     *
     * <p>NeoForge's binpatches expect the {@code @OnlyIn} stays on
     * non-SAS-listed classes; leave this {@code false} (default) for
     * NeoForge subprojects. SAS still strips from the explicit list
     * either way.
     */
    @Input
    @Optional
    public abstract Property<Boolean> getStripAllSideAnnotations();

    @OutputFile
    public abstract RegularFileProperty getOutputJar();

    @TaskAction
    public void apply() throws IOException {
        Path inputJar = getInputJar().get().getAsFile().toPath();
        Path sasDir = getSasDirectory().get().getAsFile().toPath();
        Path outJar = getOutputJar().get().getAsFile().toPath();
        Files.createDirectories(outJar.getParent());

        if (Files.exists(outJar)) {
            Files.delete(outJar);
        }

        boolean stripAll = getStripAllSideAnnotations().getOrElse(false);
        List<Path> sasFiles = listSasFiles(sasDir);
        Set<String> classesToStrip;
        if (sasFiles.isEmpty()) {
            classesToStrip = Set.of();
        } else {
            SidedAnnotationStripperParser.Result parsed = SidedAnnotationStripperParser.parse(sasFiles);
            classesToStrip = parsed.classesToStrip();
            if (!parsed.methodEntryRawLines().isEmpty()) {
                getLogger().info(
                        "Allay: deferred {} method/field-level SAS entries (whole-class strip applies; "
                                + "if a future SAS file needs targeted stripping refine "
                                + "SidedAnnotationStripperParser)", parsed.methodEntryRawLines().size());
            }
        }

        if (!stripAll && classesToStrip.isEmpty()) {
            getLogger().lifecycle(
                    "Allay: no SAS entries and stripAllSideAnnotations=false; copying input jar through unchanged");
            Files.copy(inputJar, outJar);
            return;
        }

        if (stripAll) {
            getLogger().lifecycle(
                    "Allay: stripping @OnlyIn from EVERY class in {} (Forge mode — matches mergetool "
                            + "--inject=false baseline Forge's binpatches expect)", inputJar.getFileName());
        } else {
            getLogger().lifecycle(
                    "Allay: stripping @OnlyIn from {} class(es) listed in {} SAS file(s)",
                    classesToStrip.size(), sasFiles.size());
        }

        int strippedClasses = 0;
        int totalClasses = 0;
        try (var os = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(outJar)));
             var in = new ZipInputStream(new BufferedInputStream(Files.newInputStream(inputJar)))) {
            for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                String name = entry.getName();
                byte[] payload = in.readAllBytes();
                ZipEntry copy = new ZipEntry(name);
                if (entry.getLastModifiedTime() != null) {
                    copy.setLastModifiedTime(entry.getLastModifiedTime());
                }
                if (name.endsWith(".class")) {
                    totalClasses++;
                    String internalName = name.substring(0, name.length() - ".class".length());
                    if (stripAll || classesToStrip.contains(internalName)) {
                        payload = stripOnlyIn(payload);
                        strippedClasses++;
                    }
                }
                os.putNextEntry(copy);
                os.write(payload);
                os.closeEntry();
            }
        }

        getLogger().lifecycle(
                "Allay: stripped @OnlyIn from {} of {} class entries", strippedClasses, totalClasses);
    }

    /**
     * ASM transform: read the class, copy through verbatim except
     * drop the {@code @OnlyIn} annotation if present on the class
     * header.
     */
    private static byte[] stripOnlyIn(byte[] classBytes) {
        ClassReader reader = new ClassReader(classBytes);
        // 0 flags → no COMPUTE_MAXS/COMPUTE_FRAMES needed since
        // we don't modify any method bodies. ClassReader.SKIP_CODE
        // could speed this up further but pass full reader to the
        // writer for clean round-trip.
        ClassWriter writer = new ClassWriter(reader, 0);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                if (ONLYIN_DESCRIPTOR.equals(descriptor)) {
                    // Return null = "don't emit this annotation."
                    return null;
                }
                return super.visitAnnotation(descriptor, visible);
            }
        }, 0);
        return writer.toByteArray();
    }

    private static List<Path> listSasFiles(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".sas"))
                    .sorted()
                    .toList();
        }
    }
}
