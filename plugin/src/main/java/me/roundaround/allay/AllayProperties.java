package me.roundaround.allay;

import org.gradle.api.GradleException;
import org.gradle.api.Project;
import org.gradle.api.provider.Provider;
import org.gradle.api.provider.ProviderFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * Provider-based reader for Allay's gradle.properties surface (SPEC §3).
 *
 * <p>All accessors return {@link Provider} so reads are configuration-cache
 * tracked: a property change invalidates the cache the same way it would
 * invalidate any other build input. Defaults declared in §3.2 are applied
 * here so consumers see them as a single source of truth.
 *
 * <p>Required properties (§3.1) have no default. {@link #validateRequired()}
 * eagerly checks presence and throws a {@link GradleException} listing every
 * missing property at once, so a misconfigured project gets one actionable
 * failure instead of N successive ones.
 */
public final class AllayProperties {

    public final Provider<String> groupId;
    public final Provider<String> modId;
    public final Provider<String> modVersion;
    public final Provider<String> minecraftVersion;
    public final Provider<String> loaderVersion;

    public final Provider<String> loader;
    public final Provider<Boolean> allayDisabled;
    public final Provider<Integer> javaVersion;
    public final Provider<String> fabricVersion;
    public final Provider<String> modMenuVersion;
    public final Provider<Boolean> modMenuCompileOnly;
    public final Provider<String> devLoginVersion;
    public final Provider<Boolean> initLoaderTesting;
    public final Provider<String> qslVersion;
    public final Provider<String> jetbrainsAnnotations;
    public final Provider<Boolean> allayPluginMavenLocal;
    public final Provider<Boolean> allayPluginSnapshot;
    public final Provider<String> selfHostedMavenUser;
    public final Provider<String> selfHostedMavenPass;
    public final Provider<String> activeVariant;
    public final Provider<String> modrinthToken;
    public final Provider<String> curseforgeToken;

    private AllayProperties(ProviderFactory providers) {
        this.groupId = providers.gradleProperty("group_id");
        this.modId = providers.gradleProperty("mod_id");
        this.modVersion = providers.gradleProperty("mod_version");
        this.minecraftVersion = providers.gradleProperty("minecraft_version");
        this.loaderVersion = providers.gradleProperty("loader_version");

        this.loader = providers.gradleProperty("loader").orElse("fabric");
        this.allayDisabled = providers.gradleProperty("allay_disabled").map(Boolean::parseBoolean).orElse(false);
        this.javaVersion = providers.gradleProperty("java_version").map(Integer::parseInt).orElse(25);
        this.fabricVersion = providers.gradleProperty("fabric_version");
        this.modMenuVersion = providers.gradleProperty("mod_menu_version");
        this.modMenuCompileOnly = providers.gradleProperty("mod_menu_compile_only").map(Boolean::parseBoolean).orElse(false);
        this.devLoginVersion = providers.gradleProperty("dev_login_version");
        this.initLoaderTesting = providers.gradleProperty("init_loader_testing").map(Boolean::parseBoolean).orElse(false);
        this.qslVersion = providers.gradleProperty("qsl_version");
        this.jetbrainsAnnotations = providers.gradleProperty("jetbrains_annotations");
        this.allayPluginMavenLocal = providers.gradleProperty("allay_plugin_maven_local").map(Boolean::parseBoolean).orElse(true);
        this.allayPluginSnapshot = providers.gradleProperty("allay_plugin_snapshot").map(Boolean::parseBoolean).orElse(false);
        this.selfHostedMavenUser = providers.gradleProperty("selfHostedMavenUser");
        this.selfHostedMavenPass = providers.gradleProperty("selfHostedMavenPass");
        this.activeVariant = providers.gradleProperty("activeVariant").orElse("");
        this.modrinthToken = providers.gradleProperty("modrinth_token");
        this.curseforgeToken = providers.gradleProperty("curseforge_token");
    }

    public static AllayProperties read(Project project) {
        return new AllayProperties(project.getProviders());
    }

    /**
     * Throws {@link GradleException} if any required property (§3.1) is
     * missing. Lists every missing property in one message so the user
     * doesn't fix them one at a time.
     */
    public void validateRequired() {
        List<String> missing = new ArrayList<>();
        if (!groupId.isPresent()) missing.add("group_id");
        if (!modId.isPresent()) missing.add("mod_id");
        if (!modVersion.isPresent()) missing.add("mod_version");
        if (!minecraftVersion.isPresent()) missing.add("minecraft_version");
        if (!loaderVersion.isPresent()) missing.add("loader_version");

        if (!missing.isEmpty()) {
            throw new GradleException(
                    "Allay requires the following gradle.properties values to be set: "
                            + String.join(", ", missing) + "."
                            + " See SPEC.md §3.1 for the required property surface.");
        }
    }

    /**
     * Returns {@code true} when both Maven publishing credentials are set —
     * the precondition for applying maven-publish (§5.2, §5.8).
     */
    public boolean hasMavenCredentials() {
        return selfHostedMavenUser.isPresent() && selfHostedMavenPass.isPresent();
    }

    /**
     * The full project version: {@code {modVersion}+{minecraftVersion}}.
     * Lazy — resolves only when the resulting provider is queried.
     */
    public Provider<String> fullVersion() {
        return modVersion.zip(minecraftVersion, (mv, mc) -> mv + "+" + mc);
    }
}
