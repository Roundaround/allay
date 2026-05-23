package me.roundaround.allay.game;

/**
 * Canonical naming for root-hoisted, MC-version-keyed Allay tasks.
 * AL-046 Phase 3.5.
 *
 * <p>Multi-loader Allay builds can pin different {@code minecraft_version}
 * values per loader subproject (e.g., NeoForge 26.1.2.41-beta needs
 * MC 26.1.2 bytecode for its binpatches to apply, while Forge
 * 26.1-62.0.9's coord uses MC 26.1 even though its own binpatches
 * also target a specific MC patch). Gradle requires unique task
 * names per project, so registering a single canonical
 * {@code :fetchGameJars} on root can't serve two MC versions. Suffix
 * the task name with the version instead — multiple
 * {@code fetchGameJars_v26_1_2} / {@code fetchGameJars_v26_1}
 * registrations coexist cleanly on the root project, and each loader
 * subproject looks up the one for its own MC pin.
 *
 * <h2>Version-INDEPENDENT tasks stay unsuffixed</h2>
 *
 * Some root-hoisted tasks don't depend on MC version
 * ({@code fetchVersionManifest} downloads the global Mojang manifest;
 * {@code cleanGameArtifacts} wipes the whole per-Gradle-user-home
 * cache). Those keep their plain names and don't need to flow
 * through this helper.
 */
public final class HoistedTaskNames {

    private HoistedTaskNames() {
    }

    /**
     * Mangle an MC version string into a task-name-safe suffix.
     * Replaces {@code .} and {@code -} with {@code _} so Gradle's
     * task path syntax (which uses {@code :} as a separator) doesn't
     * collide with version separators.
     *
     * <p>Examples: {@code 26.1} → {@code 26_1}, {@code 26.1.2} →
     * {@code 26_1_2}, {@code 26.1-rc-3} → {@code 26_1_rc_3}.
     */
    public static String sanitize(String mcVersion) {
        return mcVersion.replace('.', '_').replace('-', '_');
    }

    /**
     * Compute the version-suffixed name for an MC-version-dependent
     * hoisted task. {@code "fetchGameJars", "26.1.2"} →
     * {@code "fetchGameJars_v26_1_2"}.
     */
    public static String forVersion(String baseName, String mcVersion) {
        return baseName + "_v" + sanitize(mcVersion);
    }
}
