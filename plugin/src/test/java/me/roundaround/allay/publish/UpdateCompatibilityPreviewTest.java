package me.roundaround.allay.publish;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Direct coverage of the workflow-2 merge math + {@code --preview} render — the
 * branch the functional tests can't reach (they have no published version to
 * patch). Exercises the Modrinth merge vs. the CurseForge replace-only path,
 * which diverge because CurseForge's upload API has no read endpoint.
 */
class UpdateCompatibilityPreviewTest {

    private final Project project = ProjectBuilder.builder().build();
    private int counter = 0;

    private UpdateModrinthCompatibilityTask modrinthTask() {
        UpdateModrinthCompatibilityTask task = project.getTasks()
                .register("mr" + counter++, UpdateModrinthCompatibilityTask.class).get();
        task.getModrinthBaseUrl().set("https://api.modrinth.com/v2");
        return task;
    }

    private UpdateCurseForgeCompatibilityTask curseforgeTask() {
        UpdateCurseForgeCompatibilityTask task = project.getTasks()
                .register("cf" + counter++, UpdateCurseForgeCompatibilityTask.class).get();
        task.getCurseforgeBaseUrl().set("https://minecraft.curseforge.com");
        task.getCurseforgeFixedSlugs().set(List.of("Fabric"));
        return task;
    }

    @Test
    void modrinthMergeAppliesAddRemoveAndReplace() {
        UpdateModrinthCompatibilityTask add = modrinthTask();
        add.setAddVersion(List.of("26.1.2"));
        add.setRemoveVersion(List.of("26.1"));
        assertEquals(List.of("26.1.1", "26.1.2"),
                add.computeMergedGameVersions(List.of("26.1", "26.1.1")),
                "existing ∪ add ∖ remove");

        UpdateModrinthCompatibilityTask replace = modrinthTask();
        replace.setReplace(true);
        replace.setAddVersion(List.of("26.1.2", "26.1.2"));
        assertEquals(List.of("26.1.2"),
                replace.computeMergedGameVersions(List.of("26.1", "26.1.1")),
                "--replace ignores existing + dedups the add args");
    }

    @Test
    void modrinthPreviewShowsOpsAndCacheState() {
        UpdateModrinthCompatibilityTask task = modrinthTask();
        task.setAddVersion(List.of("26.1.2"));
        task.setRemoveVersion(List.of("26.1"));

        String preview = task.renderModrinthPreview("1.0.0+26.1-fabric", null);
        assertTrue(preview.contains("dry run"), "labelled a dry run");
        assertTrue(preview.contains("26.1.2"), "shows the add");
        assertTrue(preview.contains("would skip"), "unset projectId flagged as would-skip");
        assertTrue(preview.contains("not cached"), "absent cache entry surfaced");
        assertTrue(preview.contains("computed live"), "final set deferred to run time");
    }

    @Test
    void curseforgeSetIsAddArgsOnly_replaceSemantics() {
        UpdateCurseForgeCompatibilityTask task = curseforgeTask();
        task.setAddVersion(List.of("26.1.2", "26.1.2"));
        task.setRemoveVersion(List.of("26.1"));  // unsupported on CF — must not affect the set
        assertEquals(List.of("26.1.2"), task.curseforgeMcSet(),
                "CF set = deduped add args (it always replaces; remove is a no-op)");
    }

    @Test
    void curseforgePreviewShowsFullTargetSetAndRemoveWarning() {
        UpdateCurseForgeCompatibilityTask task = curseforgeTask();
        task.getCurseforgeProjectId().set(12345);
        task.setAddVersion(List.of("26.1.2"));
        task.setRemoveVersion(List.of("26.1"));

        String preview = task.renderCurseforgePreview("1.0.0+26.1-fabric", null);
        assertTrue(preview.contains("12345"), "shows the projectId");
        assertTrue(preview.contains("26.1.2, Fabric"), "target set carries the fixed loader slug");
        assertTrue(preview.contains("ignored on CurseForge"), "remove-version warning surfaced");
        assertTrue(preview.contains("manual edit required"), "absent cache entry surfaced");
    }

    @Test
    void curseforgePreviewRefusesEmptySet() {
        UpdateCurseForgeCompatibilityTask task = curseforgeTask();
        String preview = task.renderCurseforgePreview("1.0.0+26.1-fabric", "9999");
        assertTrue(preview.contains("pass --add-version"),
                "no add args → preview tells you the set would be empty");
    }
}
