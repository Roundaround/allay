package me.roundaround.allay.publish.modrinth;

/**
 * One entry in Modrinth's {@code dependencies} array. The shape matches
 * Modrinth's API directly so Gson serializes it without a custom adapter.
 *
 * <p>Modrinth dependency type values: {@code required}, {@code optional},
 * {@code incompatible}, {@code embedded}. See SPEC §4.6 for the four
 * relationship buckets the consumer DSL exposes.
 */
public record ModrinthDependency(
        String project_id,
        String dependency_type) {
}
