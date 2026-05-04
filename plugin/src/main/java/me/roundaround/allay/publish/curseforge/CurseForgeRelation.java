package me.roundaround.allay.publish.curseforge;

/**
 * One entry in CurseForge's {@code relations.projects} array on
 * upload-file metadata. CurseForge expresses dependencies by project
 * SLUG, not numeric ID — that's the one place where the upload API
 * accepts a slug rather than an ID.
 *
 * <p>Type values per CF's API: {@code embeddedLibrary},
 * {@code incompatible}, {@code optionalDependency},
 * {@code requiredDependency}, {@code tool}.
 *
 * <p>Allay's {@link me.roundaround.allay.dsl.CurseForgeDependencies}
 * stores numeric project IDs (the field type is {@code Integer}). Tasks
 * convert via the {@code api.curseforge.com} consumer endpoint or
 * accept the slug directly when the consumer added one. For now the
 * configurator passes whatever slug the consumer wrote — extending the
 * DSL to mixed Integer/String is a separate refactor if needed.
 *
 * @param slug Project slug (e.g. {@code "fabric-api"}).
 * @param type One of the CurseForge relation type names listed above.
 */
public record CurseForgeRelation(String slug, String type) {
}
