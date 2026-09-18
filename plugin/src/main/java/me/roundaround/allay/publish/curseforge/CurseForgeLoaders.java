package me.roundaround.allay.publish.curseforge;

import java.util.Locale;

/** CurseForge's "Modloader" version group — loader ids map to capitalized slugs. */
public final class CurseForgeLoaders {

    private CurseForgeLoaders() {
    }

    /** Map a loader id ({@code fabric}, {@code quilt}, …) to CurseForge's slug; unknown ids are capitalized. */
    public static String slug(String loaderId) {
        String id = loaderId.trim().toLowerCase(Locale.ROOT);
        return switch (id) {
            case "fabric" -> "Fabric";
            case "quilt" -> "Quilt";
            case "neoforge" -> "NeoForge";
            case "forge" -> "Forge";
            default -> id.isEmpty() ? id : Character.toUpperCase(id.charAt(0)) + id.substring(1);
        };
    }
}
