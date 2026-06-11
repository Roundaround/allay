package me.roundaround.allay.publish;

import me.roundaround.allay.game.MojangManifest;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Pure resolver turning a release's Minecraft-compatibility inputs (an
 * explicit list, a {@code start..end} range, or just the build's MC
 * version) into the effective {@code game_versions} list plus a
 * human-readable display range ({@code "26.1-26.1.2"}). No I/O — callers
 * read + parse the Mojang manifest and hand the parsed record in.
 *
 * <p>Range expansion enumerates every {@code release}-type version the
 * manifest lists between the two endpoints (inclusive), so a single jar
 * declared for {@code "26.1".."26.1.2"} attaches to {@code 26.1},
 * {@code 26.1.1}, and {@code 26.1.2} — the intermediate point releases
 * a consumer browsing by exact MC version would filter on.
 */
public final class GameVersionResolver {

    private GameVersionResolver() {
    }

    /** Effective {@code game_versions} (oldest→newest) + the title display range. */
    public record Resolved(List<String> gameVersions, String displayRange) {
    }

    /**
     * Resolve in precedence order: explicit list wins; else expand the
     * range; else fall back to the single build MC version.
     *
     * @param explicit   {@code release.gameVersions}, verbatim when non-empty
     * @param rangeStart inclusive low MC id, or {@code null}/blank
     * @param rangeEnd   inclusive high MC id, or {@code null}/blank (defaults to start)
     * @param single     the build's {@code minecraft_version} — the no-list/no-range fallback
     * @param manifest   Mojang manifest for ordering + range expansion (may be {@code null})
     */
    public static Resolved resolve(List<String> explicit, String rangeStart, String rangeEnd,
                                   String single, MojangManifest manifest) {
        if (explicit != null && !explicit.isEmpty()) {
            List<String> ordered = orderOldestToNewest(explicit, manifest);
            return new Resolved(ordered, displayRange(ordered));
        }
        if (rangeStart != null && !rangeStart.isBlank()) {
            String end = (rangeEnd == null || rangeEnd.isBlank()) ? rangeStart : rangeEnd;
            List<String> expanded = expandRange(rangeStart.trim(), end.trim(), manifest);
            return new Resolved(expanded, displayRange(expanded));
        }
        return new Resolved(List.of(single), single);
    }

    /**
     * Every {@code release} version between {@code start} and {@code end}
     * (inclusive), oldest→newest. Without a manifest the two endpoints are
     * the best we can do; with one, the in-between point releases are
     * filled in and snapshots/pre-releases dropped.
     */
    static List<String> expandRange(String start, String end, MojangManifest manifest) {
        if (manifest == null || manifest.versions() == null) {
            return start.equals(end) ? List.of(start) : List.of(start, end);
        }
        List<MojangManifest.VersionEntry> versions = manifest.versions();
        int iStart = indexOf(versions, start);
        int iEnd = indexOf(versions, end);
        if (iStart < 0 || iEnd < 0) {
            throw new IllegalArgumentException(
                    "minecraftVersions range endpoint not found in the Mojang manifest: '"
                            + (iStart < 0 ? start : end) + "'. Check the spelling against a real release id.");
        }
        // Manifest is newest-first, so the window runs [min(idx)..max(idx)].
        int lo = Math.min(iStart, iEnd);
        int hi = Math.max(iStart, iEnd);
        List<String> out = new ArrayList<>();
        for (int i = lo; i <= hi; i++) {
            MojangManifest.VersionEntry v = versions.get(i);
            if ("release".equals(v.type())) {
                out.add(v.id());
            }
        }
        Collections.reverse(out);
        return out;
    }

    /** Sort an explicit list oldest→newest by manifest position; unknown ids trail in original order. */
    static List<String> orderOldestToNewest(List<String> ids, MojangManifest manifest) {
        List<String> distinct = new ArrayList<>(new LinkedHashSet<>(ids));
        if (manifest == null || manifest.versions() == null) {
            return distinct;
        }
        Map<String, Integer> index = new LinkedHashMap<>();
        List<MojangManifest.VersionEntry> versions = manifest.versions();
        for (int i = 0; i < versions.size(); i++) {
            index.putIfAbsent(versions.get(i).id(), i);
        }
        // Higher manifest index = older (newest-first manifest) → list it first.
        distinct.sort(Comparator.comparingInt((String id) -> index.getOrDefault(id, Integer.MIN_VALUE)).reversed());
        return distinct;
    }

    private static String displayRange(List<String> ordered) {
        if (ordered.isEmpty()) {
            return "";
        }
        if (ordered.size() == 1) {
            return ordered.get(0);
        }
        return ordered.get(0) + "-" + ordered.get(ordered.size() - 1);
    }

    private static int indexOf(List<MojangManifest.VersionEntry> versions, String id) {
        for (int i = 0; i < versions.size(); i++) {
            if (id.equals(versions.get(i).id())) {
                return i;
            }
        }
        return -1;
    }
}
