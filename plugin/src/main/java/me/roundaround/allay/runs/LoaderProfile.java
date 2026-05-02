package me.roundaround.allay.runs;

/**
 * Catalog of mod-loader launch entry points (SPEC §5.16). Allay currently
 * only supports Fabric on Minecraft 26.1+; additional loaders can be added
 * here as new enum constants without touching the run config wiring.
 */
public enum LoaderProfile {
    FABRIC("fabric",
            "net.fabricmc.loader.impl.launch.knot.KnotClient",
            "net.fabricmc.loader.impl.launch.knot.KnotServer");

    private final String id;
    private final String clientMainClass;
    private final String serverMainClass;

    LoaderProfile(String id, String clientMainClass, String serverMainClass) {
        this.id = id;
        this.clientMainClass = clientMainClass;
        this.serverMainClass = serverMainClass;
    }

    public String id() {
        return id;
    }

    public String clientMainClass() {
        return clientMainClass;
    }

    public String serverMainClass() {
        return serverMainClass;
    }
}
