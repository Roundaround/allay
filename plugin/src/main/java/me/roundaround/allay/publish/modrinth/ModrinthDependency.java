package me.roundaround.allay.publish.modrinth;

/**
 * One entry in Modrinth's {@code dependencies} array. The shape matches
 * Modrinth's API directly so Gson serializes it without a custom adapter.
 *
 * <p>Modrinth dependency type values: {@code required}, {@code optional},
 * {@code incompatible}, {@code embedded}. The four relationship buckets
 * map to the consumer DSL's {@code required}/{@code optional}/{@code incompatible}/{@code embedded} calls.
 */
public record ModrinthDependency(
        String project_id,
        String dependency_type) {
}
