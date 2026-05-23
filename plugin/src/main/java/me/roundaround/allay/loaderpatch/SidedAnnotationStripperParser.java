package me.roundaround.allay.loaderpatch;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Parses Forge's {@code .sas} (Side Annotation Stripper) config files.
 * AL-046 Phase 3.6.
 *
 * <h2>Format</h2>
 *
 * Text file, one entry per line:
 *
 * <ul>
 *   <li>Lines starting with {@code #} are comments (skip).</li>
 *   <li>Blank lines are skipped.</li>
 *   <li>Lines with no leading whitespace declare a CLASS whose
 *       side annotations should be entirely stripped:
 *       {@code net/minecraft/client/server/LanServerPinger}.</li>
 *   <li>Lines starting with a TAB ({@code \t}) declare a METHOD or
 *       FIELD within the most recently declared class whose side
 *       annotation should be stripped:
 *       {@code \tsomeMethod(I)V}.</li>
 * </ul>
 *
 * <p>The format is what Forge's {@code forge:checkAndFixSAS} task
 * generates and what mergetool's {@code Stripper} consumes. Allay
 * doesn't ship its own SAS files; consumers' loader userdev jars
 * (Forge specifically) ship them and Allay applies them.
 *
 * <h2>Output model</h2>
 *
 * Right now Allay only consumes the class-level entries (whole-class
 * strip — the only entry shape Forge 26.1-62.0.9's
 * {@code sas/forge.sas} actually uses). Method/field-level entries
 * are parsed and stored as a sidecar list but the applier currently
 * does a whole-class strip when ANY entry for a class is present.
 * Refine if a future SAS file needs targeted method-level stripping.
 */
public final class SidedAnnotationStripperParser {

    /**
     * Result of parsing one or more .sas files combined. Both fields
     * are JVM-internal slashed class names
     * (e.g. {@code net/minecraft/client/server/LanServerPinger}).
     */
    public record Result(Set<String> classesToStrip,
                         List<String> methodEntryRawLines) {
    }

    private SidedAnnotationStripperParser() {
    }

    public static Result parse(List<Path> sasFiles) throws IOException {
        Set<String> classes = new TreeSet<>();
        List<String> methodLines = new ArrayList<>();
        String currentClass = null;
        for (Path sas : sasFiles) {
            for (String raw : Files.readAllLines(sas, StandardCharsets.UTF_8)) {
                if (raw.isBlank() || raw.startsWith("#")) {
                    continue;
                }
                if (raw.charAt(0) == '\t' || raw.charAt(0) == ' ') {
                    // Method/field-level entry. Defer to a future
                    // refinement; for now the class-level strip
                    // covers everything in scope.
                    methodLines.add((currentClass == null ? "<orphan>" : currentClass)
                            + " " + raw.trim());
                    continue;
                }
                currentClass = raw.trim();
                classes.add(currentClass);
            }
        }
        return new Result(Collections.unmodifiableSet(classes),
                Collections.unmodifiableList(methodLines));
    }
}
