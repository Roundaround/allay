package me.roundaround.allay.resources;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import me.roundaround.allay.annotations.ScanResult;
import me.roundaround.allay.util.Util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Manifest patcher for Fabric's {@code fabric.mod.json}. Implements the
 * full SPEC §5.5 step-2 contract:
 *
 * <ol>
 *   <li>Top-level defaults filled in if missing ({@code schemaVersion: 1},
 *       {@code id}, {@code version}, {@code icon}, {@code environment}).</li>
 *   <li>Auto-detected entrypoints merged into the {@code entrypoints} map,
 *       with types sorted in the canonical order
 *       ({@code main → client → server → preLaunch → modmenu → other (alpha)}).</li>
 *   <li>Auto-discovered mixin configs added to the {@code mixins} array
 *       (sorted, deduped).</li>
 *   <li>Resolved injected-interface entries inverted (interface → targets
 *       becomes target → interfaces) and merged into
 *       {@code custom["loom:injected_interfaces"]} with slashed class names.</li>
 *   <li>{@code depends.minecraft} filled in if missing, using the configured
 *       game version with the patch component replaced by {@code "*"}
 *       (via {@link Util#replacePatchWithWildcard}).</li>
 *   <li>{@code depends.fabric-api} filled in as {@code "*"} when
 *       {@code fabric_version} is set and the key is missing.</li>
 *   <li>{@code Built with Allay v{version}.} footer appended to the
 *       description if not already present.</li>
 *   <li>{@code ${modId}} and {@code ${version}} tokens expanded as a final
 *       string-level pass over the rendered JSON.</li>
 * </ol>
 *
 * <p>Output is pretty-printed JSON to keep diffs readable.
 */
public final class FabricManifestPatcher implements ManifestPatcher {

    private static final List<String> KNOWN_ENTRYPOINT_TYPE_ORDER =
            List.of("main", "client", "server", "preLaunch", "modmenu");

    private static final String INJECTED_INTERFACES_KEY = "loom:injected_interfaces";

    private static final Pattern TOKEN = Pattern.compile("\\$\\{([a-zA-Z_][a-zA-Z0-9_]*)\\}");

    @Override
    public PatchResult patch(String sourceContent, PatchContext context) {
        JsonObject manifest = parseOrEmpty(sourceContent);

        applyTopLevelDefaults(manifest, context.license(), context.displayName(), context.icon());
        // Library entrypoints from libBundle JARs. Merged FIRST so library
        // bootstrap runs before the consumer's own entrypoints — Trove's
        // TroveFabricEntrypoint installs PathAccessor + Env, and the consumer's
        // ModMain.onInitialize commonly reaches into those (e.g. via
        // GameScopedFileStore.getConfigDirectory → PathAccessor.get) on the
        // first line; running the consumer first would IllegalStateException.
        // mergeEntrypoints' LinkedHashSet dedupes within each type, so a
        // consumer that has already listed a library FQN manually won't see
        // double-invocation. Loader-gated to Fabric upstream in
        // PopulateModResourcesTask; for TOML loaders this map is empty and
        // the call is a no-op.
        mergeEntrypoints(manifest, context.libraryEntrypoints());
        mergeEntrypoints(manifest, context.scanResult().entrypoints());
        mergeMixinConfigs(manifest, context.mixinConfigFilenames());
        mergeInjectedInterfaces(manifest, context.scanResult().injectedInterfaces());
        applyAccessWidener(manifest, context.accessTransformsPath());
        ensureMinecraftDependency(manifest, context.minecraftVersion());
        if (context.fabricApiVersion() != null && !context.fabricApiVersion().isBlank()) {
            ensureFabricApiDependency(manifest);
        }
        applyAuthors(manifest, context.authors());
        applyContact(manifest, context.repository(), context.homepage(), context.issues());
        applyDescription(manifest, context.description(), context.allayVersion());

        String rendered = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(manifest);
        String expanded = expandTokens(rendered, Map.of(
                "modId", context.modId(),
                "version", context.fullVersion()
        ));
        // Fabric ships injected interfaces inline under custom.loom:injected_interfaces;
        // no sidecar needed.
        return PatchResult.inlineOnly(expanded);
    }

    private static JsonObject parseOrEmpty(String sourceContent) {
        if (sourceContent == null || sourceContent.isBlank()) {
            return new JsonObject();
        }
        JsonElement parsed = JsonParser.parseString(sourceContent);
        if (!parsed.isJsonObject()) {
            return new JsonObject();
        }
        return parsed.getAsJsonObject();
    }

    private static void applyTopLevelDefaults(JsonObject manifest, String license, String displayName, String logoFile) {
        // The order here is the order keys land in the JsonObject when missing — the
        // resulting manifest follows the conventional fabric.mod.json shape.
        if (!manifest.has("schemaVersion")) {
            manifest.addProperty("schemaVersion", 1);
        }
        if (!manifest.has("id")) {
            manifest.addProperty("id", "${modId}");
        }
        if (!manifest.has("version")) {
            manifest.addProperty("version", "${version}");
        }
        if (!manifest.has("license")) {
            String lic = (license != null && !license.isBlank()) ? license : "All Rights Reserved";
            manifest.addProperty("license", lic);
        }
        if (!manifest.has("name")) {
            String name = (displayName != null && !displayName.isBlank()) ? displayName : "${modId}";
            manifest.addProperty("name", name);
        }
        if (!manifest.has("icon")) {
            String icon = (logoFile != null && !logoFile.isBlank()) ? logoFile : "assets/${modId}/icon.png";
            manifest.addProperty("icon", icon);
        }
        if (!manifest.has("environment")) {
            manifest.addProperty("environment", "*");
        }
    }

    private static void mergeEntrypoints(JsonObject manifest, Map<String, List<String>> discovered) {
        if (discovered == null || discovered.isEmpty()) {
            return;
        }
        JsonObject existing = manifest.has("entrypoints") && manifest.get("entrypoints").isJsonObject()
                ? manifest.getAsJsonObject("entrypoints")
                : new JsonObject();

        // Union existing + discovered per type; LinkedHashSet preserves insertion order
        // within each type so a manually-listed entrypoint stays at the top of its bucket.
        Map<String, Set<String>> merged = new LinkedHashMap<>();
        for (String type : existing.keySet()) {
            JsonElement arr = existing.get(type);
            if (arr != null && arr.isJsonArray()) {
                Set<String> bucket = merged.computeIfAbsent(type, k -> new LinkedHashSet<>());
                for (JsonElement el : arr.getAsJsonArray()) {
                    if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
                        bucket.add(el.getAsString());
                    }
                }
            }
        }
        for (Map.Entry<String, List<String>> e : discovered.entrySet()) {
            merged.computeIfAbsent(e.getKey(), k -> new LinkedHashSet<>()).addAll(e.getValue());
        }

        // Rebuild in canonical type order: known sequence first, then alpha for any others.
        JsonObject rebuilt = new JsonObject();
        List<String> orderedTypes = new ArrayList<>();
        for (String known : KNOWN_ENTRYPOINT_TYPE_ORDER) {
            if (merged.containsKey(known)) {
                orderedTypes.add(known);
            }
        }
        List<String> others = new ArrayList<>();
        for (String t : merged.keySet()) {
            if (!KNOWN_ENTRYPOINT_TYPE_ORDER.contains(t)) {
                others.add(t);
            }
        }
        Collections.sort(others);
        orderedTypes.addAll(others);

        for (String type : orderedTypes) {
            Set<String> entries = merged.get(type);
            if (entries.isEmpty()) {
                continue;
            }
            JsonArray arr = new JsonArray();
            for (String ref : entries) {
                arr.add(ref);
            }
            rebuilt.add(type, arr);
        }
        manifest.add("entrypoints", rebuilt);
    }

    private static void mergeMixinConfigs(JsonObject manifest, List<String> discoveredFilenames) {
        Set<String> merged = new TreeSet<>();
        if (manifest.has("mixins") && manifest.get("mixins").isJsonArray()) {
            for (JsonElement el : manifest.getAsJsonArray("mixins")) {
                if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
                    merged.add(el.getAsString());
                }
            }
        }
        if (discoveredFilenames != null) {
            merged.addAll(discoveredFilenames);
        }
        if (merged.isEmpty()) {
            return;
        }
        JsonArray arr = new JsonArray();
        for (String name : merged) {
            arr.add(name);
        }
        manifest.add("mixins", arr);
    }

    private static void mergeInjectedInterfaces(JsonObject manifest, Map<String, List<String>> ifaceToTargets) {
        if (ifaceToTargets == null || ifaceToTargets.isEmpty()) {
            return;
        }
        // Invert: target → set of interfaces. Class names use slashes per loader convention.
        Map<String, Set<String>> targetToIfaces = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : ifaceToTargets.entrySet()) {
            String iface = e.getKey().replace('.', '/');
            for (String target : e.getValue()) {
                targetToIfaces.computeIfAbsent(target.replace('.', '/'), k -> new TreeSet<>()).add(iface);
            }
        }

        JsonObject custom = manifest.has("custom") && manifest.get("custom").isJsonObject()
                ? manifest.getAsJsonObject("custom")
                : new JsonObject();
        JsonObject existing = custom.has(INJECTED_INTERFACES_KEY)
                && custom.get(INJECTED_INTERFACES_KEY).isJsonObject()
                ? custom.getAsJsonObject(INJECTED_INTERFACES_KEY)
                : new JsonObject();

        // Merge with anything the user pre-declared.
        for (String key : existing.keySet()) {
            JsonElement arr = existing.get(key);
            if (arr != null && arr.isJsonArray()) {
                Set<String> bucket = targetToIfaces.computeIfAbsent(key, k -> new TreeSet<>());
                for (JsonElement el : arr.getAsJsonArray()) {
                    if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
                        bucket.add(el.getAsString());
                    }
                }
            }
        }

        // Sort target keys alphabetically for stable output.
        Map<String, Set<String>> sortedByTarget = new java.util.TreeMap<>(targetToIfaces);
        JsonObject rebuilt = new JsonObject();
        for (Map.Entry<String, Set<String>> e : sortedByTarget.entrySet()) {
            JsonArray arr = new JsonArray();
            for (String iface : e.getValue()) {
                arr.add(iface);
            }
            rebuilt.add(e.getKey(), arr);
        }
        custom.add(INJECTED_INTERFACES_KEY, rebuilt);
        manifest.add("custom", custom);
    }

    /**
     * SPEC §5.17 step 3 (Fabric): emit the top-level {@code accessWidener}
     * field pointing at the JAR-root file that
     * {@link PopulateModResourcesTask} copied through from the consumer's
     * {@code src/main/resources/}. The path argument is null when no AW
     * was authored (or when running in library mode — that case never
     * reaches this patcher, since the task is disabled).
     *
     * <p>A pre-existing manually-declared {@code accessWidener} field is
     * left untouched. This matches the broader "consumer's choices win"
     * tie-breaking direction Allay uses for every other manifest patch.
     */
    private static void applyAccessWidener(JsonObject manifest, String accessTransformsPath) {
        if (accessTransformsPath == null || accessTransformsPath.isBlank()) {
            return;
        }
        if (manifest.has("accessWidener")) {
            return;
        }
        manifest.addProperty("accessWidener", accessTransformsPath);
    }

    private static void ensureMinecraftDependency(JsonObject manifest, String minecraftVersion) {
        JsonObject depends = manifest.has("depends") && manifest.get("depends").isJsonObject()
                ? manifest.getAsJsonObject("depends")
                : new JsonObject();
        if (!depends.has("minecraft")) {
            depends.addProperty("minecraft", Util.replacePatchWithWildcard(minecraftVersion));
        }
        manifest.add("depends", depends);
    }

    private static void ensureFabricApiDependency(JsonObject manifest) {
        JsonObject depends = manifest.has("depends") && manifest.get("depends").isJsonObject()
                ? manifest.getAsJsonObject("depends")
                : new JsonObject();
        if (!depends.has("fabric-api")) {
            depends.addProperty("fabric-api", "*");
        }
        manifest.add("depends", depends);
    }

    /**
     * Resolve the description in three tiers:
     * <ol>
     *   <li>If the consumer's authored manifest already carries a
     *       {@code description}, that wins (matches the "consumer's
     *       choices win" tie-breaking the rest of the patcher uses).</li>
     *   <li>Otherwise, if the DSL ({@code allay.description}) supplied
     *       one, seed with it.</li>
     *   <li>Otherwise, start from empty.</li>
     * </ol>
     * <p>Then append the {@code Built with Allay v{version}.} footer
     * unconditionally (it's idempotent — a second pass through the same
     * manifest finds the footer already present and skips the append).
     */
    private static void applyDescription(JsonObject manifest, String dslDescription, String allayVersion) {
        String version = allayVersion.endsWith("-SNAPSHOT")
                ? allayVersion.substring(0, allayVersion.length() - "-SNAPSHOT".length())
                : allayVersion;
        String footer = "Built with Allay v" + version + ".";
        String existing = manifest.has("description") && manifest.get("description").isJsonPrimitive()
                ? manifest.get("description").getAsString()
                : "";
        String base;
        if (!existing.isEmpty()) {
            base = existing;
        } else if (dslDescription != null && !dslDescription.isEmpty()) {
            base = dslDescription;
        } else {
            base = "";
        }
        if (base.contains(footer)) {
            manifest.add("description", new JsonPrimitive(base));
            return;
        }
        String updated = base.isEmpty() ? footer : base + "\n" + footer;
        manifest.add("description", new JsonPrimitive(updated));
    }

    /**
     * Emit {@code authors} as a JSON array of strings when the DSL list
     * is non-empty AND the consumer's authored manifest doesn't already
     * carry an {@code authors} field. An authored field wins (per the
     * patcher's standard tie-breaking) — useful when the consumer wants
     * the richer {@code [{name, contact}]} object form that Fabric also
     * accepts and Allay's flat {@code List<String>} can't express.
     */
    private static void applyAuthors(JsonObject manifest, List<String> dslAuthors) {
        if (dslAuthors == null || dslAuthors.isEmpty()) {
            return;
        }
        if (manifest.has("authors")) {
            return;
        }
        JsonArray arr = new JsonArray();
        for (String author : dslAuthors) {
            if (author != null && !author.isEmpty()) {
                arr.add(author);
            }
        }
        if (arr.isEmpty()) {
            return;
        }
        manifest.add("authors", arr);
    }

    /**
     * Set {@code contact.sources}, {@code contact.homepage}, and
     * {@code contact.issues} from DSL values when not already present.
     */
    private static void applyContact(JsonObject manifest, String repository, String homepage, String issues) {
        boolean hasAny = (repository != null && !repository.isBlank())
                || (homepage != null && !homepage.isBlank())
                || (issues != null && !issues.isBlank());
        if (!hasAny) {
            return;
        }
        JsonObject contact = manifest.has("contact") && manifest.get("contact").isJsonObject()
                ? manifest.getAsJsonObject("contact")
                : new JsonObject();
        if (repository != null && !repository.isBlank() && !contact.has("sources")) {
            contact.addProperty("sources", repository);
        }
        if (homepage != null && !homepage.isBlank() && !contact.has("homepage")) {
            contact.addProperty("homepage", homepage);
        }
        if (issues != null && !issues.isBlank() && !contact.has("issues")) {
            contact.addProperty("issues", issues);
        }
        manifest.add("contact", contact);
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
