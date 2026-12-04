package me.roundaround.allay.resources;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import me.roundaround.allay.util.toml.TomlDocument;
import me.roundaround.allay.util.toml.TomlTable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Manifest patcher for the TOML-based loaders — NeoForge
 * ({@code META-INF/neoforge.mods.toml}) and Forge ({@code META-INF/mods.toml}).
 * Both share the same schema for the fields Allay touches at 26.1+, so a
 * single class parameterized by {@link #loaderDependencyId} handles both;
 * if the schemas diverge later this can split into two classes behind the
 * {@link ManifestPatcher} interface without disturbing the dispatch in
 * {@link PopulateModResourcesTask}.
 *
 * <p>What's patched:
 * <ul>
 *   <li>Top-level {@code modLoader} (default {@code "javafml"}) and
 *       {@code loaderVersion} ({@code [{loader_version},)} range) when missing.</li>
 *   <li>{@code [[mods]]} table: ensures one entry exists; fills missing
 *       {@code modId}, {@code version}, {@code displayName}, {@code logoFile}
 *       defaults via {@code ${modId}} / {@code ${version}} tokens, plus
 *       {@code iconFile} on NeoForge only — its 26.2+ mod list renders a
 *       per-row icon from that key, which Forge's mod list has no analog for.</li>
 *   <li>Description footer ({@code Built with Allay v{version}.}) appended
 *       to the [[mods]] entry's description if not already present.</li>
 *   <li>{@code [[mixins]] config = "..."} entries — one per discovered mixin
 *       config filename, sorted, deduped against existing entries.</li>
 *   <li>{@code [[dependencies.{modId}]]} entries for the active loader
 *       (NeoForge / Forge) and Minecraft, both with
 *       {@code versionRange = "[X,)"} and {@code type = "required"} when
 *       the dep isn't already declared.</li>
 *   <li>Final {@code ${modId}} / {@code ${version}} token expansion over
 *       the rendered TOML string.</li>
 * </ul>
 *
 * <p>Interface injections produce a SIDECAR JSON file referenced from
 * the {@code [[mods]]} entry's {@code interfaceInjections} key (the same
 * mechanism {@link me.roundaround.allay.injections.TomlSourceManifestUpdater}
 * uses for the source manifest). The JSON has the same target → interfaces
 * shape Loom uses on Fabric.
 *
 * <p>What's <strong>not</strong> patched (intentional gap):
 * <ul>
 *   <li>Allay's {@code @Entrypoint} annotation has no NeoForge/Forge analog
 *       in the manifest — those loaders use {@code @Mod}-annotated classes
 *       discovered by FML at runtime. The patcher therefore does not emit
 *       an {@code entrypoints} section on NeoForge/Forge. It does, however,
 *       <strong>validate</strong> that the consumer's compiled classes
 *       carry exactly one {@code @Mod} class whose value matches the
 *       configured {@code mod_id}; the scanner records every {@code @Mod}
 *       it sees, and a missing/duplicate/mismatched annotation fails the
 *       build with an actionable message rather than producing a silently
 *       broken JAR that FML won't discover at runtime.</li>
 * </ul>
 */
public final class TomlManifestPatcher implements ManifestPatcher {

    /**
     * Sidecar path matching {@link me.roundaround.allay.injections.TomlSourceManifestUpdater#DEFAULT_SIDECAR_RELATIVE_PATH}
     * — populate-time output and source-tree updates land at the same
     * conventional location.
     */
    public static final String INTERFACE_INJECTIONS_SIDECAR_PATH =
            "META-INF/interface_injections.json";

    private static final Pattern TOKEN = Pattern.compile("\\$\\{([a-zA-Z_][a-zA-Z0-9_]*)\\}");

    private final String loaderDependencyId;

    public TomlManifestPatcher(String loaderDependencyId) {
        this.loaderDependencyId = loaderDependencyId;
    }

    @Override
    public PatchResult patch(String sourceContent, PatchContext context) {
        validateModAnnotation(context);

        TomlDocument config = parseOrEmpty(sourceContent);

        applyTopLevelDefaults(config, context);
        TomlTable modsEntry = ensureModsEntry(config);
        String effectiveLogo = (context.logoFile() != null && !context.logoFile().isBlank())
                ? context.logoFile() : context.icon();
        applyModsEntryDefaults(modsEntry, context.displayName(), effectiveLogo,
                context.icon(), loaderDependencyId);
        applyRequiredSide(modsEntry, context.requiredSide(), loaderDependencyId);
        applyAuthors(modsEntry, context.authors());
        applyRepository(modsEntry, context.repository());
        applyHomepage(modsEntry, context.homepage());
        applyIssueTracker(config, context.issues());
        applyDescription(modsEntry, context);
        addMixinConfigs(config, context);
        addAccessTransformers(config, context, loaderDependencyId);
        addDependencies(config, context);

        // Interface injections: write the manifest key + return a sidecar
        // JSON describing the target → interfaces map. When the scanner
        // didn't find any, both the key and the sidecar are omitted.
        List<SidecarFile> sidecars = new ArrayList<>();
        Map<String, List<String>> injectedInterfaces =
                context.scanResult().injectedInterfaces();
        if (injectedInterfaces != null && !injectedInterfaces.isEmpty()) {
            modsEntry.set("interfaceInjections", INTERFACE_INJECTIONS_SIDECAR_PATH);
            sidecars.add(new SidecarFile(
                    INTERFACE_INJECTIONS_SIDECAR_PATH,
                    renderInjectionsJson(injectedInterfaces)));
        }

        String rendered = config.render();
        String expanded = expandTokens(rendered, Map.of(
                "modId", context.modId(),
                "version", context.fullVersion()
        ));
        return new PatchResult(expanded, sidecars);
    }

    /**
     * Enforce the FML class-discovery contract: the consumer must ship
     * exactly one class annotated with NeoForge's or Forge's {@code @Mod}
     * (the scanner records both descriptors into
     * {@link me.roundaround.allay.annotations.ScanResult#modAnnotations()}),
     * and that annotation's value must equal the configured
     * {@code mod_id}. Any deviation fails the build with an actionable
     * message — FML wouldn't load a JAR with zero or mismatched
     * {@code @Mod} classes anyway, so failing here surfaces the problem
     * during build instead of at game-launch time.
     */
    private static void validateModAnnotation(PatchContext context) {
        Map<String, String> mods = context.scanResult().modAnnotations();
        String modId = context.modId();
        if (mods == null || mods.isEmpty()) {
            throw new IllegalStateException(
                    "Allay: no @Mod-annotated class found in compiled output."
                            + " NeoForge/Forge discover mod entry points by class scan, not"
                            + " by manifest registration — annotate your mod's entry-point"
                            + " class with @Mod(\"" + modId + "\") so FML picks it up at runtime.");
        }
        if (mods.size() > 1) {
            throw new IllegalStateException(
                    "Allay: multiple @Mod-annotated classes found "
                            + mods.keySet()
                            + ". FML expects exactly one @Mod class per mod;"
                            + " keep one and remove the rest.");
        }
        Map.Entry<String, String> only = mods.entrySet().iterator().next();
        String classFqn = only.getKey();
        String declared = only.getValue();
        if (!modId.equals(declared)) {
            throw new IllegalStateException(
                    "Allay: @Mod value \"" + declared + "\" on " + classFqn
                            + " does not match mod_id \"" + modId + "\"."
                            + " FML pairs the @Mod class to the manifest entry by id —"
                            + " update one to match the other.");
        }
    }

    /**
     * Convert the scan result's {@code interface FQN → list of target FQNs}
     * map to the sidecar's {@code target/Class → [iface/A, iface/B]} JSON
     * shape (inverted, slashed FQNs, sorted on both axes). Same shape
     * Loom uses on Fabric for {@code custom.loom:injected_interfaces}.
     */
    private static String renderInjectionsJson(Map<String, List<String>> ifaceToTargets) {
        TreeMap<String, TreeSet<String>> targetToInterfaces = new TreeMap<>();
        for (var entry : ifaceToTargets.entrySet()) {
            String iface = entry.getKey().replace('.', '/');
            for (String target : entry.getValue()) {
                String targetSlashed = target.replace('.', '/');
                targetToInterfaces.computeIfAbsent(targetSlashed, k -> new TreeSet<>()).add(iface);
            }
        }
        JsonObject root = new JsonObject();
        for (var entry : targetToInterfaces.entrySet()) {
            JsonArray arr = new JsonArray();
            for (String iface : entry.getValue()) {
                arr.add(iface);
            }
            root.add(entry.getKey(), arr);
        }
        return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root);
    }

    private static TomlDocument parseOrEmpty(String sourceContent) {
        if (sourceContent == null || sourceContent.isBlank()) {
            return TomlDocument.empty();
        }
        return TomlDocument.parse(sourceContent);
    }

    private void applyTopLevelDefaults(TomlDocument config, PatchContext context) {
        if (!config.contains("license")) {
            String license = (context.license() != null && !context.license().isBlank())
                    ? context.license() : "All Rights Reserved";
            config.set("license", license);
        }
        if (!config.contains("modLoader")) {
            config.set("modLoader", "javafml");
        }
        if (!config.contains("loaderVersion")) {
            config.set("loaderVersion", deriveTopLevelLoaderVersionRange(context.loaderVersion()));
        }
    }

    private String deriveTopLevelLoaderVersionRange(String version) {
        if ("neoforge".equals(loaderDependencyId)) {
            return "[1,)";
        }
        String major = version.contains(".") ? version.substring(0, version.indexOf('.')) : version;
        return "[" + major + ",)";
    }

    /**
     * Bounds the {@code minecraft} dependency to the minor line the mod
     * was built against — {@code 26.1} becomes {@code [26.1,26.2)}.
     *
     * <p>An open-ended {@code [26.1,)} would let a 26.1 build load on
     * 26.2 and every release after it, which is exactly the crash the
     * range exists to prevent. This mirrors what the Fabric patcher
     * already emits via {@code Util.replacePatchWithWildcard}
     * ({@code 26.1.*}): same accepted set, expressed in Maven range
     * syntax. Patch components are dropped from the lower bound for the
     * same reason Fabric drops them — {@code 26.1.2} and {@code 26.1}
     * are one compatibility line.
     *
     * <p>Falls back to an open range only when the version has no
     * numeric minor to increment (a snapshot id like {@code 26w14a}),
     * where no bound can be computed honestly.
     */
    static String deriveMinecraftVersionRange(String minecraftVersion) {
        if (minecraftVersion == null || minecraftVersion.isBlank()) {
            return "[0,)";
        }
        String[] parts = minecraftVersion.split("\\.");
        if (parts.length >= 2) {
            try {
                int minor = Integer.parseInt(parts[1]);
                return "[" + parts[0] + "." + parts[1] + ","
                        + parts[0] + "." + (minor + 1) + ")";
            } catch (NumberFormatException ignored) {
                // Non-numeric minor — fall through to the open range.
            }
        }
        return "[" + minecraftVersion + ",)";
    }

    private String deriveDependencyVersionRange(String version) {
        if ("neoforge".equals(loaderDependencyId)) {
            int lastDot = version.lastIndexOf('.');
            if (lastDot > 0) {
                return "[" + version.substring(0, lastDot) + ",)";
            }
        }
        // Forge: 62.0.9 → [62.0.0,)
        String[] parts = version.split("\\.");
        if (parts.length >= 2) {
            return "[" + parts[0] + ".0.0,)";
        }
        return "[" + version + ",)";
    }

    /**
     * Ensures {@code [[mods]]} has at least one entry and returns the
     * first one (Allay only patches the first entry; consumers with
     * multi-mod manifests get their later entries left untouched).
     */
    private static TomlTable ensureModsEntry(TomlDocument config) {
        List<TomlTable> mods = config.getOrElse("mods", new ArrayList<TomlTable>());
        if (mods.isEmpty()) {
            mods.add(TomlDocument.newTable());
        }
        config.set("mods", mods);
        return mods.get(0);
    }

    private static void applyModsEntryDefaults(TomlTable modsEntry, String displayName,
                                               String logoFile, String iconFile, String loaderId) {
        if (!modsEntry.contains("modId")) {
            modsEntry.set("modId", "${modId}");
        }
        if (!modsEntry.contains("version")) {
            modsEntry.set("version", "${version}");
        }
        if (!modsEntry.contains("displayName")) {
            String name = (displayName != null && !displayName.isBlank()) ? displayName : "${modId}";
            modsEntry.set("displayName", name);
        }
        if (!modsEntry.contains("logoFile")) {
            String logo = (logoFile != null && !logoFile.isBlank()) ? logoFile : "assets/${modId}/icon.png";
            modsEntry.set("logoFile", logo);
        }
        // NeoForge 26.2+ draws a per-row mod-list icon from iconFile; Forge's screen has no such key
        if ("neoforge".equals(loaderId) && !modsEntry.contains("iconFile")) {
            String icon = (iconFile != null && !iconFile.isBlank()) ? iconFile : "assets/${modId}/icon.png";
            modsEntry.set("iconFile", icon);
        }
    }

    private static void applyRequiredSide(TomlTable modsEntry, String requiredSide, String loaderId) {
        String displayTest = displayTestFor(requiredSide);
        // only Forge still reads displayTest; NeoForge dropped it before 26.1
        if (displayTest != null && "forge".equals(loaderId) && !modsEntry.contains("displayTest")) {
            modsEntry.set("displayTest", displayTest);
        }
    }

    private static String displayTestFor(String requiredSide) {
        if (requiredSide == null || requiredSide.isBlank()) {
            return null;
        }
        return switch (requiredSide.trim().toLowerCase(Locale.ROOT)) {
            case "both" -> null;
            case "server" -> "IGNORE_SERVER_VERSION";
            case "client" -> "IGNORE_ALL_VERSION";
            default -> throw new IllegalStateException(
                    "allay.requiredSide must be \"both\", \"server\" or \"client\", not \"" + requiredSide + "\"");
        };
    }

    /**
     * Mirror of {@link FabricManifestPatcher}'s description resolution:
     * authored manifest description wins; otherwise DSL value
     * ({@code allay.description}); otherwise empty. Then append the
     * {@code Built with Allay v{version}.} footer unconditionally (still
     * idempotent — a second pass finds the footer already present and
     * skips).
     */
    private static void applyDescription(TomlTable modsEntry, PatchContext context) {
        String version = context.allayVersion();
        if (version.endsWith("-SNAPSHOT")) {
            version = version.substring(0, version.length() - "-SNAPSHOT".length());
        }
        String footer = "Built with Allay v" + version + ".";
        String existing = modsEntry.getOrElse("description", "");
        String base;
        if (existing != null && !existing.isEmpty()) {
            base = existing;
        } else if (context.description() != null && !context.description().isEmpty()) {
            base = context.description();
        } else {
            base = "";
        }
        if (base.contains(footer)) {
            modsEntry.set("description", base);
            return;
        }
        String updated = base.isEmpty() ? footer : base + "\n" + footer;
        modsEntry.set("description", updated);
    }

    /**
     * Emit {@code [[mods]].authors} as a single comma-joined string when
     * the DSL list is non-empty AND the consumer's authored manifest
     * doesn't already carry one. Both NeoForge's and Forge's TOML schemas
     * store authors as a single string (unlike Fabric's array), so
     * Allay's {@code ListProperty<String>} is joined with {@code ", "}
     * here.
     */
    private static void applyAuthors(TomlTable modsEntry, List<String> dslAuthors) {
        if (dslAuthors == null || dslAuthors.isEmpty()) {
            return;
        }
        if (modsEntry.contains("authors")) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (String author : dslAuthors) {
            if (author == null || author.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(author);
        }
        if (sb.length() == 0) {
            return;
        }
        modsEntry.set("authors", sb.toString());
    }

    /**
     * Set {@code [[mods]].sourceURL} to the DSL-supplied repository URL
     * when the field isn't already present. Distinct from
     * {@code displayURL} (which would be a future mod-homepage knob);
     * Allay's {@code allay.repository} maps to the loader's source-tree
     * URL field, matching {@code contact.sources} on Fabric.
     */
    private static void applyRepository(TomlTable modsEntry, String repository) {
        if (repository == null || repository.isBlank()) {
            return;
        }
        if (modsEntry.contains("sourceURL")) {
            return;
        }
        modsEntry.set("sourceURL", repository);
    }

    private static void applyHomepage(TomlTable modsEntry, String homepage) {
        if (homepage == null || homepage.isBlank()) {
            return;
        }
        if (modsEntry.contains("displayURL")) {
            return;
        }
        modsEntry.set("displayURL", homepage);
    }

    private static void applyIssueTracker(TomlDocument config, String issues) {
        if (issues == null || issues.isBlank()) {
            return;
        }
        if (config.contains("issueTrackerURL")) {
            return;
        }
        config.set("issueTrackerURL", issues);
    }

    private static void addMixinConfigs(TomlDocument config, PatchContext context) {
        List<TomlTable> existing = config.getOrElse("mixins", new ArrayList<TomlTable>());
        // TreeSet collects + sorts + dedupes the union of existing entries' "config" fields
        // and the freshly-discovered filenames.
        Set<String> all = new TreeSet<>();
        for (TomlTable entry : existing) {
            Object name = entry.get("config");
            if (name instanceof String s) {
                all.add(s);
            }
        }
        if (context.mixinConfigFilenames() != null) {
            all.addAll(context.mixinConfigFilenames());
        }
        if (all.isEmpty()) {
            return;
        }
        List<TomlTable> rebuilt = new ArrayList<>();
        for (String filename : all) {
            TomlTable entry = TomlDocument.newTable();
            entry.set("config", filename);
            rebuilt.add(entry);
        }
        config.set("mixins", rebuilt);
    }

    /**
     * Declare the access-transformer file path in the
     * manifest. The two TOML loaders diverge here at MC 26.1+:
     * <ul>
     *   <li><b>NeoForge</b> reads {@code accessTransformers} as an array of
     *       tables — {@code [[accessTransformers]]} with a {@code file = "…"}
     *       key per entry.</li>
     *   <li><b>Forge</b> (FML 62.x) reads it as a top-level array of path
     *       <em>strings</em> — {@code accessTransformers = ["META-INF/…"]}.
     *       {@code ModFile.identifyMods} casts the element to {@code List}
     *       and each entry to {@code String}, then resolves it as a jar
     *       resource. Emitting a {@code [accessTransformers]} single table
     *       (parses to a map) or NeoForge's array-of-tables form both crash
     *       Forge mod discovery with a {@code ClassCastException} (…cannot
     *       be cast to {@code java.util.List} / {@code java.lang.String}).</li>
     * </ul>
     */
    private static void addAccessTransformers(TomlDocument config, PatchContext context, String loaderId) {
        String path = context.accessTransformsPath();
        if (path == null || path.isBlank()) {
            return;
        }
        if ("forge".equals(loaderId)) {
            // Top-level array of path strings. Preserve any existing string
            // entries (consumer-authored), drop non-string entries (an invalid
            // shape on Forge), and ensure our path is present exactly once.
            List<String> paths = new ArrayList<>();
            Object existing = config.get("accessTransformers");
            if (existing instanceof List<?> list) {
                for (Object item : list) {
                    if (item instanceof String s && !paths.contains(s)) {
                        paths.add(s);
                    }
                }
            }
            if (!paths.contains(path)) {
                paths.add(path);
            }
            config.set("accessTransformers", paths);
        } else {
            List<TomlTable> existing = config.getOrElse("accessTransformers", new ArrayList<TomlTable>());
            for (TomlTable entry : existing) {
                Object filePath = entry.get("file");
                if (filePath instanceof String s && path.equals(s)) {
                    return;
                }
            }
            TomlTable entry = TomlDocument.newTable();
            entry.set("file", path);
            existing.add(entry);
            config.set("accessTransformers", existing);
        }
    }

    private void addDependencies(TomlDocument config, PatchContext context) {
        // TOML path: dependencies.{modId}. We use the multi-element path API to avoid
        // the dot-string parser splitting on dots inside a modId (rare, but possible).
        List<String> depPath = List.of("dependencies", context.modId());
        List<TomlTable> deps = config.getOrElse(depPath, new ArrayList<TomlTable>());

        Set<String> existingDepIds = new LinkedHashSet<>();
        for (TomlTable dep : deps) {
            Object id = dep.get("modId");
            if (id instanceof String s) {
                existingDepIds.add(s);
            }
        }

        if (!existingDepIds.contains(loaderDependencyId)) {
            deps.add(buildDependency(loaderDependencyId, deriveDependencyVersionRange(context.loaderVersion())));
        }
        if (!existingDepIds.contains("minecraft")) {
            deps.add(buildDependency("minecraft", deriveMinecraftVersionRange(context.minecraftVersion())));
        }
        config.set(depPath, deps);
    }

    private static TomlTable buildDependency(String modId, String versionRange) {
        TomlTable dep = TomlDocument.newTable();
        dep.set("modId", modId);
        // Both fields say "this dep is required". NeoForge reads `type`
        // and accepts {"required","optional","incompatible","discouraged"};
        // Forge reads `mandatory` (boolean) only and throws
        // InvalidModFileException("Missing required field mandatory in
        // dependency") if it's absent — even though the consumer ships a
        // semantically-equivalent `type = "required"` next to it. Emitting
        // BOTH lets one consumer manifest parse cleanly on either loader's
        // TOML reader. The two reads are independent inside ModInfo so
        // there's no "which one wins" conflict.
        dep.set("type", "required");
        dep.set("mandatory", true);
        dep.set("versionRange", versionRange);
        dep.set("ordering", "NONE");
        dep.set("side", "BOTH");
        return dep;
    }

    static String expandTokens(String value, Map<String, String> bindings) {
        if (value == null || value.indexOf('$') < 0) {
            return value;
        }
        Matcher m = TOKEN.matcher(value);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String key = m.group(1);
            String replacement = bindings.containsKey(key) ? bindings.get(key) : m.group();
            m.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(out);
        return out.toString();
    }
}
