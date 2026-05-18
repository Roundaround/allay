package me.roundaround.allay.resources;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import me.roundaround.allay.util.Util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Manifest patcher for Quilt's {@code quilt.mod.json} (SPEC §5.5 step 2).
 *
 * <p>The schema is broadly analogous to Fabric's but lives one level
 * deeper: identity, metadata, entrypoints, and dependencies sit under a
 * top-level {@code quilt_loader} object instead of at the root. The
 * patcher mirrors {@link FabricManifestPatcher}'s contract:
 *
 * <ol>
 *   <li>Top-level defaults filled in if missing ({@code schema_version: 1},
 *       {@code quilt_loader.group}, {@code quilt_loader.id},
 *       {@code quilt_loader.version},
 *       {@code quilt_loader.metadata.icon}).</li>
 *   <li>Auto-detected entrypoints merged into
 *       {@code quilt_loader.entrypoints} with the same canonical type
 *       ordering Fabric uses; Quilt's loader accepts the Fabric entrypoint
 *       type names through its fabric-compatibility layer (which Quilt
 *       always pulls in via Quilted Fabric API).</li>
 *   <li>Auto-discovered mixin configs added to the top-level
 *       {@code mixin} array (sorted, deduped).</li>
 *   <li>Resolved injected-interface entries inverted (interface → targets
 *       becomes target → interfaces) and merged into
 *       {@code quilt_loader.injected_interfaces} with slashed class
 *       names — same shape as Fabric, different parent.</li>
 *   <li>{@code quilt_loader.depends} grows {@code minecraft} and
 *       {@code quilt_loader} entries when missing. Unlike Fabric's
 *       {@code depends: {…}} map, Quilt's {@code depends: [{id, versions}, …]}
 *       is an array-of-objects, so the merge walks the array to skip a
 *       pre-existing entry with the same {@code id}.</li>
 *   <li>{@code quilted_fabric_api} dep added when {@code fabric_version}
 *       is set and the key isn't already present.</li>
 *   <li>{@code Built with Allay v{version}.} footer appended to
 *       {@code quilt_loader.metadata.description} if not already
 *       present.</li>
 *   <li>{@code ${modId}} and {@code ${version}} tokens expanded as a final
 *       string-level pass over the rendered JSON.</li>
 * </ol>
 *
 * <p>Output is pretty-printed JSON to keep diffs readable. Quilt ships its
 * injection map inline under {@code quilt_loader.injected_interfaces}; no
 * sidecar is needed.
 */
public final class QuiltManifestPatcher implements ManifestPatcher {

    private static final List<String> KNOWN_ENTRYPOINT_TYPE_ORDER =
            List.of("main", "client", "server", "preLaunch", "modmenu");

    private static final String INJECTED_INTERFACES_KEY = "injected_interfaces";

    private static final Pattern TOKEN = Pattern.compile("\\$\\{([a-zA-Z_][a-zA-Z0-9_]*)\\}");

    @Override
    public PatchResult patch(String sourceContent, PatchContext context) {
        JsonObject manifest = parseOrEmpty(sourceContent);

        applySchemaVersion(manifest);
        JsonObject quiltLoader = ensureObject(manifest, "quilt_loader");
        JsonObject metadata = ensureObject(quiltLoader, "metadata");

        applyIdentityDefaults(quiltLoader, context);
        applyMetadataDefaults(metadata, context);
        mergeEntrypoints(quiltLoader, context.scanResult().entrypoints());
        mergeMixinConfigs(manifest, context.mixinConfigFilenames());
        mergeInjectedInterfaces(quiltLoader, context.scanResult().injectedInterfaces());
        applyAccessWidener(manifest, context.accessTransformsPath());
        ensureMinecraftDependency(quiltLoader, context.minecraftVersion());
        ensureQuiltLoaderDependency(quiltLoader, context.loaderVersion());
        if (context.fabricApiVersion() != null && !context.fabricApiVersion().isBlank()) {
            ensureQuiltedFabricApiDependency(quiltLoader);
        }
        applyAuthors(metadata, context.authors());
        applyRepositoryContact(metadata, context.repository());
        applyDescription(metadata, context.description(), context.allayVersion());

        String rendered = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(manifest);
        String expanded = expandTokens(rendered, Map.of(
                "modId", context.modId(),
                "version", context.fullVersion()
        ));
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

    private static JsonObject ensureObject(JsonObject parent, String key) {
        if (parent.has(key) && parent.get(key).isJsonObject()) {
            return parent.getAsJsonObject(key);
        }
        JsonObject created = new JsonObject();
        parent.add(key, created);
        return created;
    }

    private static void applySchemaVersion(JsonObject manifest) {
        if (!manifest.has("schema_version")) {
            manifest.addProperty("schema_version", 1);
        }
    }

    private static void applyIdentityDefaults(JsonObject quiltLoader, PatchContext context) {
        if (!quiltLoader.has("group")) {
            quiltLoader.addProperty("group", context.groupId());
        }
        if (!quiltLoader.has("id")) {
            quiltLoader.addProperty("id", "${modId}");
        }
        if (!quiltLoader.has("version")) {
            quiltLoader.addProperty("version", "${version}");
        }
    }

    private static void applyMetadataDefaults(JsonObject metadata, PatchContext context) {
        if (!metadata.has("icon")) {
            metadata.addProperty("icon", "assets/${modId}/icon.png");
        }
    }

    private static void mergeEntrypoints(JsonObject quiltLoader, Map<String, List<String>> discovered) {
        if (discovered == null || discovered.isEmpty()) {
            return;
        }
        JsonObject existing = quiltLoader.has("entrypoints") && quiltLoader.get("entrypoints").isJsonObject()
                ? quiltLoader.getAsJsonObject("entrypoints")
                : new JsonObject();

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
        quiltLoader.add("entrypoints", rebuilt);
    }

    private static void mergeMixinConfigs(JsonObject manifest, List<String> discoveredFilenames) {
        Set<String> merged = new TreeSet<>();
        if (manifest.has("mixin") && manifest.get("mixin").isJsonArray()) {
            for (JsonElement el : manifest.getAsJsonArray("mixin")) {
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
        manifest.add("mixin", arr);
    }

    private static void mergeInjectedInterfaces(JsonObject quiltLoader, Map<String, List<String>> ifaceToTargets) {
        if (ifaceToTargets == null || ifaceToTargets.isEmpty()) {
            return;
        }
        Map<String, Set<String>> targetToIfaces = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : ifaceToTargets.entrySet()) {
            String iface = e.getKey().replace('.', '/');
            for (String target : e.getValue()) {
                targetToIfaces.computeIfAbsent(target.replace('.', '/'), k -> new TreeSet<>()).add(iface);
            }
        }

        JsonObject existing = quiltLoader.has(INJECTED_INTERFACES_KEY)
                && quiltLoader.get(INJECTED_INTERFACES_KEY).isJsonObject()
                ? quiltLoader.getAsJsonObject(INJECTED_INTERFACES_KEY)
                : new JsonObject();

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

        Map<String, Set<String>> sortedByTarget = new TreeMap<>(targetToIfaces);
        JsonObject rebuilt = new JsonObject();
        for (Map.Entry<String, Set<String>> e : sortedByTarget.entrySet()) {
            JsonArray arr = new JsonArray();
            for (String iface : e.getValue()) {
                arr.add(iface);
            }
            rebuilt.add(e.getKey(), arr);
        }
        quiltLoader.add(INJECTED_INTERFACES_KEY, rebuilt);
    }

    /**
     * SPEC §5.17 step 3 (Quilt): emit the top-level {@code access_widener}
     * field pointing at the JAR-root file that
     * {@link PopulateModResourcesTask} copied through. Quilt borrows
     * Fabric's field name but uses snake_case per its own schema
     * convention. A pre-existing manually-declared field wins (matches
     * the "consumer's choices win" tie-breaking direction).
     */
    private static void applyAccessWidener(JsonObject manifest, String accessTransformsPath) {
        if (accessTransformsPath == null || accessTransformsPath.isBlank()) {
            return;
        }
        if (manifest.has("access_widener")) {
            return;
        }
        manifest.addProperty("access_widener", accessTransformsPath);
    }

    private static void ensureMinecraftDependency(JsonObject quiltLoader, String minecraftVersion) {
        if (dependsHasId(quiltLoader, "minecraft")) {
            return;
        }
        addDependsEntry(quiltLoader,
                "minecraft", Util.replacePatchWithWildcard(minecraftVersion));
    }

    private static void ensureQuiltLoaderDependency(JsonObject quiltLoader, String loaderVersion) {
        if (dependsHasId(quiltLoader, "quilt_loader")) {
            return;
        }
        String versions = (loaderVersion == null || loaderVersion.isBlank())
                ? "*"
                : ">=" + loaderVersion;
        addDependsEntry(quiltLoader, "quilt_loader", versions);
    }

    private static void ensureQuiltedFabricApiDependency(JsonObject quiltLoader) {
        if (dependsHasId(quiltLoader, "quilted_fabric_api")) {
            return;
        }
        addDependsEntry(quiltLoader, "quilted_fabric_api", "*");
    }

    private static boolean dependsHasId(JsonObject quiltLoader, String id) {
        if (!quiltLoader.has("depends") || !quiltLoader.get("depends").isJsonArray()) {
            return false;
        }
        for (JsonElement el : quiltLoader.getAsJsonArray("depends")) {
            if (el.isJsonObject() && el.getAsJsonObject().has("id")
                    && el.getAsJsonObject().get("id").isJsonPrimitive()
                    && id.equals(el.getAsJsonObject().get("id").getAsString())) {
                return true;
            }
            // Quilt also accepts a bare-string short form for "any version of mod X".
            if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()
                    && id.equals(el.getAsString())) {
                return true;
            }
        }
        return false;
    }

    private static void addDependsEntry(JsonObject quiltLoader, String id, String versions) {
        JsonArray depends = quiltLoader.has("depends") && quiltLoader.get("depends").isJsonArray()
                ? quiltLoader.getAsJsonArray("depends")
                : new JsonArray();
        JsonObject entry = new JsonObject();
        entry.addProperty("id", id);
        entry.addProperty("versions", versions);
        depends.add(entry);
        quiltLoader.add("depends", depends);
    }

    /**
     * Resolve the description in three tiers:
     * <ol>
     *   <li>If the consumer's authored manifest already carries
     *       {@code quilt_loader.metadata.description}, that wins.</li>
     *   <li>Otherwise, if the DSL ({@code allay.description}) supplied
     *       one, seed with it.</li>
     *   <li>Otherwise, start from empty.</li>
     * </ol>
     * <p>Then append the {@code Built with Allay v{version}.} footer
     * unconditionally (idempotent — a second pass through the same
     * manifest finds the footer already present and skips the append).
     */
    private static void applyDescription(JsonObject metadata, String dslDescription, String allayVersion) {
        String footer = "Built with Allay v" + allayVersion + ".";
        String existing = metadata.has("description") && metadata.get("description").isJsonPrimitive()
                ? metadata.get("description").getAsString()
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
            metadata.add("description", new JsonPrimitive(base));
            return;
        }
        String updated = base.isEmpty() ? footer : base + " " + footer;
        metadata.add("description", new JsonPrimitive(updated));
    }

    /**
     * Quilt's {@code quilt_loader.metadata.contributors} is an
     * object mapping author → role string. Allay's flat
     * {@code List<String>} of authors can't express the role axis
     * directly, so each DSL-supplied name is recorded with role
     * {@code "Author"} — the conventional fallback the Quilt schema
     * documents. An authored {@code contributors} object wins (per the
     * patcher's standard tie-breaking) so consumers who want richer
     * roles can author the rich form directly.
     */
    private static void applyAuthors(JsonObject metadata, List<String> dslAuthors) {
        if (dslAuthors == null || dslAuthors.isEmpty()) {
            return;
        }
        if (metadata.has("contributors")) {
            return;
        }
        JsonObject contributors = new JsonObject();
        boolean any = false;
        for (String author : dslAuthors) {
            if (author != null && !author.isEmpty()) {
                contributors.addProperty(author, "Author");
                any = true;
            }
        }
        if (!any) {
            return;
        }
        metadata.add("contributors", contributors);
    }

    /**
     * Quilt's {@code quilt_loader.metadata.contact} sub-object accepts
     * {@code homepage} / {@code issues} / {@code sources}. Allay's DSL
     * {@code repository} maps to {@code sources}; sibling fields stay
     * untouched for the consumer to author directly until matching DSL
     * properties land.
     */
    private static void applyRepositoryContact(JsonObject metadata, String repository) {
        if (repository == null || repository.isBlank()) {
            return;
        }
        JsonObject contact = metadata.has("contact") && metadata.get("contact").isJsonObject()
                ? metadata.getAsJsonObject("contact")
                : new JsonObject();
        if (contact.has("sources")) {
            return;
        }
        contact.addProperty("sources", repository);
        metadata.add("contact", contact);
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
