package me.roundaround.allay.publish.description;

/**
 * A mod-hosting platform the description pipeline renders for. Selects which
 * host-scoped markers survive and whether the CurseForge flavor downgrade runs.
 */
public enum DescriptionHost {
    MODRINTH("modrinth"),
    CURSEFORGE("curseforge");

    private final String slug;

    DescriptionHost(String slug) {
        this.slug = slug;
    }

    /** Marker prefix and rendered-file stem — {@code modrinth} / {@code curseforge}. */
    public String slug() {
        return this.slug;
    }

    /** {@code {host}-description.md}, the rendered artifact's filename. */
    public String descriptionFileName() {
        return this.slug + "-description.md";
    }
}
