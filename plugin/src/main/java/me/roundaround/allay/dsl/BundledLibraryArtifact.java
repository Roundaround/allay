package me.roundaround.allay.dsl;

import java.io.File;
import java.io.Serializable;

/**
 * A CC-friendly snapshot of one resolved {@code libBundle} artifact —
 * the {@code (group, artifactId, file)} triple Allay's per-library
 * extractors need. Used in place of Gradle's
 * {@link org.gradle.api.artifacts.result.ResolvedArtifactResult}, which
 * isn't serializable under {@code --configuration-cache}.
 *
 * <p>Built once at task-input wiring time via a {@code Provider} chain
 * that maps the {@link org.gradle.api.artifacts.ArtifactCollection}'s
 * resolved artifacts to this record. Per-task {@code SetProperty} holds
 * the snapshot; the cache stores it as a vanilla serialized record.
 */
public record BundledLibraryArtifact(String group, String artifactId, File file) implements Serializable {

    /**
     * Derive the {@link LibraryIdentity} this artifact belongs to. Library
     * short name is the collapsed first-dash segment of the artifact id
     * (see {@code LibraryBundleConfigurator.collapseToLibraryShortName}),
     * so {@code trove-fabric-core} and {@code trove-fabric-gui} both
     * collapse to {@code (me.roundaround, trove)}.
     */
    public LibraryIdentity identity() {
        int firstDash = artifactId.indexOf('-');
        String shortName = firstDash < 0 ? artifactId : artifactId.substring(0, firstDash);
        return new LibraryIdentity(group, shortName);
    }
}
