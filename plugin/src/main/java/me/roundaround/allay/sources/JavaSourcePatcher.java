package me.roundaround.allay.sources;

import me.roundaround.allay.classtweaker.ClassTweaker;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * AL-012: rewrite Vineflower-decompiled source files to reflect the
 * consumer's interface injections + class tweaker directives, so IDE
 * navigation against the patched MC sources matches what the loader
 * actually exposes at runtime.
 *
 * <p>The patcher operates on one source file at a time. Inputs:
 * <ul>
 *   <li>The dotted FQN of the source's top-level class (derived by
 *       the caller from the JAR path — Vineflower output mirrors
 *       Java's package-to-directory layout).</li>
 *   <li>The full source text.</li>
 *   <li>The merged set of edits applicable to that class — interface
 *       injections from {@code @InjectedInterface} declarations AND
 *       Class Tweaker directives.</li>
 * </ul>
 *
 * <h2>Patch semantics</h2>
 *
 * <ul>
 *   <li><strong>Interface injections / {@code inject-interface}</strong>:
 *       add the injected interface FQNs to the class declaration's
 *       {@code implements} clause (creating one if absent), plus
 *       matching {@code import} statements at the top of the file.</li>
 *   <li><strong>{@code accessible class/field/method}</strong>: rewrite
 *       the leading visibility modifier (or insert {@code public} when
 *       package-private) on the target's declaration line.</li>
 *   <li><strong>{@code extendable class/method} +
 *       {@code mutable field}</strong>: strip the {@code final} modifier
 *       from the target's declaration line.</li>
 *   <li><strong>{@code extend-enum}</strong>: appended as a comment near
 *       the top of the file. Vineflower's enum output doesn't lend
 *       itself to safe constant injection (the inserted constant would
 *       need to share constructor signature + position with existing
 *       values), and this is an IDE-aid step — the comment surfaces
 *       which constants the loader adds at runtime without breaking
 *       compilation of the source view.</li>
 * </ul>
 *
 * <h2>Best-effort + idempotent</h2>
 *
 * The patcher is regex-based — same trade-off
 * {@link me.roundaround.allay.injections.SourceFileScanner} accepts for
 * its source-tree pass. Pathological decompiler output may slip through
 * unmodified; that's a soft failure (the user sees the un-patched
 * source, the runtime patch still applies), not a build break.
 *
 * <p>Running the patcher twice on the same input produces the same
 * output — already-public modifiers stay public; already-implemented
 * interfaces aren't duplicated; existing imports aren't re-added.
 */
public final class JavaSourcePatcher {

    private static final Pattern PACKAGE_LINE = Pattern.compile(
            "(?m)^\\s*package\\s+[\\w.]+\\s*;\\s*");

    /**
     * Captures the top-level class/interface/enum declaration. Group
     * structure:
     * <ol>
     *   <li>leading whitespace + modifiers
     *       (e.g. {@code "public abstract "}).</li>
     *   <li>{@code class|interface|enum}.</li>
     *   <li>simple type name.</li>
     *   <li>full text between the name and the opening brace
     *       (extends + implements + generics).</li>
     * </ol>
     */
    private static final Pattern TOP_LEVEL_DECL = Pattern.compile(
            "(?m)^(\\s*(?:(?:public|protected|private|static|final|abstract|sealed|non-sealed|strictfp)\\s+)*)"
                    + "(class|interface|enum)\\s+(\\w+)"
                    + "([^{]*?)\\{");

    private JavaSourcePatcher() {
    }

    /**
     * Apply every edit relevant to {@code classFqn} (the source file's
     * top-level class) to {@code source}. Returns the rewritten text.
     */
    public static String patch(String classFqn, String source, PatchPlan plan) {
        if (source == null || source.isEmpty() || plan.isEmpty()) {
            return source;
        }

        String patched = source;
        Set<String> injectedInterfaces = plan.injectedInterfacesFor(classFqn);
        if (!injectedInterfaces.isEmpty()) {
            patched = applyInjectedInterfaces(patched, classFqn, injectedInterfaces);
        }

        for (ClassTweaker.Entry entry : plan.tweakerEntriesFor(classFqn)) {
            patched = applyTweaker(patched, entry, classFqn);
        }

        return patched;
    }

    /**
     * Rewrite the top-level type declaration to {@code implements} the
     * given FQNs (creating an implements clause if absent), and ensure
     * matching {@code import} lines exist.
     */
    private static String applyInjectedInterfaces(String source, String classFqn, Set<String> interfaces) {
        Matcher decl = TOP_LEVEL_DECL.matcher(source);
        if (!decl.find()) {
            return source;
        }

        String kind = decl.group(2);
        if ("interface".equals(kind)) {
            // Interfaces extend other interfaces; injected-interface
            // semantics don't apply to interfaces (the runtime would
            // refuse the injection too). Skip silently — and skip the
            // import write too so the file is left bit-identical.
            return source;
        }

        // Add imports for any interface that lives in a different package
        // than the patched class. Done before the implements rewrite so
        // simpleNameIfImported() below can pick up the just-added imports
        // and produce a simple-name clause when possible.
        String selfPackage = packageOf(classFqn);
        for (String iface : interfaces) {
            if (!packageOf(iface).equals(selfPackage) && !iface.startsWith("java.lang.")) {
                source = ensureImport(source, iface);
            }
        }

        // The source string may have grown from ensureImport above; re-run
        // the declaration matcher on the current text so substring offsets
        // are valid for the rewrite below.
        decl = TOP_LEVEL_DECL.matcher(source);
        if (!decl.find()) {
            return source;
        }

        String modifiers = decl.group(1);
        String name = decl.group(3);
        String middle = decl.group(4);

        Set<String> existing = new LinkedHashSet<>();
        String prefix;
        int implIdx = middle.indexOf("implements");
        if (implIdx >= 0) {
            // "class Foo extends Bar implements A, B<T> "
            prefix = middle.substring(0, implIdx + "implements".length());
            String list = middle.substring(implIdx + "implements".length());
            for (String entry : list.split(",")) {
                String trimmed = entry.trim().replaceAll("<.*>", "");
                if (!trimmed.isEmpty()) {
                    existing.add(trimmed);
                }
            }
        } else {
            prefix = middle.stripTrailing() + " implements";
        }

        Set<String> merged = new LinkedHashSet<>(existing);
        for (String iface : interfaces) {
            String simpleOrFqn = simpleNameIfImported(iface, source);
            merged.add(simpleOrFqn);
        }
        if (merged.equals(existing)) {
            return source;
        }

        String rebuilt = modifiers + kind + " " + name + prefix + " " + String.join(", ", merged) + " {";
        return source.substring(0, decl.start()) + rebuilt + source.substring(decl.end());
    }

    /**
     * Apply a single Class Tweaker entry. Each directive maps to a
     * surgical line-level rewrite; nothing here parses Java
     * syntactically, so the patcher trades precision for resilience
     * to decompiler-output variance.
     */
    private static String applyTweaker(String source, ClassTweaker.Entry entry, String classFqn) {
        ClassTweaker.Target target = entry.target();
        switch (entry.directive()) {
            case ACCESSIBLE: {
                if (target instanceof ClassTweaker.ClassTarget c) {
                    if (!classMatches(c.name(), classFqn)) return source;
                    return widenClassVisibility(source);
                }
                if (target instanceof ClassTweaker.FieldTarget f) {
                    if (!classMatches(f.owner(), classFqn)) return source;
                    return widenMemberVisibility(source, f.name(), false);
                }
                if (target instanceof ClassTweaker.MethodTarget m) {
                    if (!classMatches(m.owner(), classFqn)) return source;
                    return widenMemberVisibility(source, m.name(), true);
                }
                return source;
            }
            case EXTENDABLE: {
                if (target instanceof ClassTweaker.ClassTarget c) {
                    if (!classMatches(c.name(), classFqn)) return source;
                    return stripClassFinal(source);
                }
                if (target instanceof ClassTweaker.MethodTarget m) {
                    if (!classMatches(m.owner(), classFqn)) return source;
                    return stripMemberFinal(source, m.name(), true);
                }
                return source;
            }
            case MUTABLE: {
                if (target instanceof ClassTweaker.FieldTarget f) {
                    if (!classMatches(f.owner(), classFqn)) return source;
                    return stripMemberFinal(source, f.name(), false);
                }
                return source;
            }
            case INJECT_INTERFACE: {
                if (!(target instanceof ClassTweaker.InterfaceInjectionTarget i)) return source;
                if (!classMatches(i.targetClass(), classFqn)) return source;
                String ifaceFqn = i.interfaceClass().replace('/', '.');
                return applyInjectedInterfaces(source, classFqn, Set.of(ifaceFqn));
            }
            case EXTEND_ENUM: {
                if (!(target instanceof ClassTweaker.EnumExtensionTarget e)) return source;
                if (!classMatches(e.targetEnum(), classFqn)) return source;
                String marker = "// Allay: extend-enum adds at runtime: " + e.constantName();
                if (source.contains(marker)) return source;
                return insertAfterPackage(source, marker);
            }
        }
        return source;
    }

    /**
     * Find the top-level class declaration line and overwrite the
     * visibility modifier with {@code public}. Already-public classes
     * are left as-is.
     */
    private static String widenClassVisibility(String source) {
        Matcher decl = TOP_LEVEL_DECL.matcher(source);
        if (!decl.find()) return source;
        String modifiers = decl.group(1);
        if (containsModifier(modifiers, "public")) return source;
        String stripped = stripVisibility(modifiers);
        String rebuilt = stripped + "public " + decl.group(2) + " " + decl.group(3) + decl.group(4) + "{";
        return source.substring(0, decl.start()) + rebuilt + source.substring(decl.end());
    }

    /**
     * Strip {@code final} from the top-level class declaration.
     */
    private static String stripClassFinal(String source) {
        Matcher decl = TOP_LEVEL_DECL.matcher(source);
        if (!decl.find()) return source;
        String modifiers = decl.group(1);
        if (!containsModifier(modifiers, "final")) return source;
        String stripped = removeModifier(modifiers, "final");
        String rebuilt = stripped + decl.group(2) + " " + decl.group(3) + decl.group(4) + "{";
        return source.substring(0, decl.start()) + rebuilt + source.substring(decl.end());
    }

    /**
     * Find a member declaration line ({@code ... name(...)} for methods,
     * {@code ... name [=;]} for fields) and ensure its visibility is
     * {@code public}. The match is line-scoped — the patcher won't
     * touch declarations inside method bodies or nested classes (those
     * never lead with a modifier keyword on the line).
     */
    private static String widenMemberVisibility(String source, String memberName, boolean isMethod) {
        Pattern p = memberDeclPattern(memberName, isMethod);
        Matcher m = p.matcher(source);
        StringBuilder out = new StringBuilder();
        int last = 0;
        while (m.find()) {
            String leading = m.group(1);
            String rest = source.substring(m.start(2), m.end());
            String modifiers = m.group(1);
            if (containsModifier(modifiers, "public")) {
                continue;
            }
            String widened = leading.replaceAll("\\b(private|protected)\\b", "").replaceAll("\\s{2,}", " ");
            if (!widened.contains("public")) {
                widened = widened + "public ";
            }
            out.append(source, last, m.start(1)).append(widened).append(rest);
            last = m.end();
        }
        if (last == 0) return source;
        out.append(source, last, source.length());
        return out.toString();
    }

    /**
     * Strip {@code final} from a member declaration line.
     */
    private static String stripMemberFinal(String source, String memberName, boolean isMethod) {
        Pattern p = memberDeclPattern(memberName, isMethod);
        Matcher m = p.matcher(source);
        StringBuilder out = new StringBuilder();
        int last = 0;
        while (m.find()) {
            String leading = m.group(1);
            if (!containsModifier(leading, "final")) continue;
            String stripped = removeModifier(leading, "final");
            String rest = source.substring(m.start(2), m.end());
            out.append(source, last, m.start(1)).append(stripped).append(rest);
            last = m.end();
        }
        if (last == 0) return source;
        out.append(source, last, source.length());
        return out.toString();
    }

    private static Pattern memberDeclPattern(String memberName, boolean isMethod) {
        // (?m) line-anchored. Group 1 = leading whitespace + modifiers
        // up to the type. Group 2 = the rest of the declaration (type
        // through to "name(" or "name;"/"name =").
        String name = Pattern.quote(memberName);
        if (isMethod) {
            return Pattern.compile(
                    "(?m)^([ \\t]+(?:(?:public|protected|private|static|final|abstract|"
                            + "synchronized|native|default|strictfp)\\s+)+)"
                            + "([\\w.<>,?\\[\\]\\s]+?\\s+" + name + "\\s*\\([^)]*\\))");
        }
        return Pattern.compile(
                "(?m)^([ \\t]+(?:(?:public|protected|private|static|final|volatile|transient)\\s+)+)"
                        + "([\\w.<>,?\\[\\]\\s]+?\\s+" + name + "\\s*[=;])");
    }

    /**
     * Insert {@code line} right after the package declaration (or at
     * the file's top if no package line is present). Used by
     * {@link #applyTweaker} for the {@code extend-enum} marker comment.
     */
    private static String insertAfterPackage(String source, String line) {
        Matcher m = PACKAGE_LINE.matcher(source);
        if (m.find()) {
            return source.substring(0, m.end()) + "\n" + line + "\n" + source.substring(m.end());
        }
        return line + "\n" + source;
    }

    /**
     * If {@code source} doesn't already import {@code fqn}, insert an
     * {@code import} line after the last existing import (or after the
     * package line if no imports are present yet).
     */
    private static String ensureImport(String source, String fqn) {
        String importStmt = "import " + fqn + ";";
        if (source.contains(importStmt)) return source;

        Pattern existingImports = Pattern.compile("(?m)^import\\s+[\\w.*]+\\s*;\\s*$");
        Matcher m = existingImports.matcher(source);
        int lastEnd = -1;
        while (m.find()) {
            lastEnd = m.end();
        }
        if (lastEnd >= 0) {
            return source.substring(0, lastEnd) + "\n" + importStmt + source.substring(lastEnd);
        }
        Matcher pkg = PACKAGE_LINE.matcher(source);
        if (pkg.find()) {
            return source.substring(0, pkg.end()) + "\n\n" + importStmt + "\n" + source.substring(pkg.end());
        }
        return importStmt + "\n" + source;
    }

    /**
     * If a fully-qualified interface name shares its simple name with
     * an existing import for the same FQN, return the simple name so
     * the rewritten {@code implements} clause stays consistent with
     * how the rest of the file refers to types. Otherwise return the
     * FQN unchanged so the reference resolves regardless of imports.
     */
    private static String simpleNameIfImported(String fqn, String source) {
        int dot = fqn.lastIndexOf('.');
        if (dot < 0) return fqn;
        String simple = fqn.substring(dot + 1);
        if (source.contains("import " + fqn + ";")) {
            return simple;
        }
        return fqn;
    }

    private static boolean classMatches(String slashedOrDotted, String classFqn) {
        return slashedOrDotted.replace('/', '.').equals(classFqn);
    }

    private static String packageOf(String classFqn) {
        int dot = classFqn.lastIndexOf('.');
        return dot < 0 ? "" : classFqn.substring(0, dot);
    }

    private static boolean containsModifier(String text, String modifier) {
        return Pattern.compile("\\b" + Pattern.quote(modifier) + "\\b").matcher(text).find();
    }

    private static String removeModifier(String text, String modifier) {
        return text.replaceAll("\\b" + Pattern.quote(modifier) + "\\b\\s*", "");
    }

    private static String stripVisibility(String text) {
        return text.replaceAll("\\b(public|protected|private)\\b\\s*", "");
    }

    /**
     * Per-class plan: which interface FQNs to inject and which Class
     * Tweaker entries to apply. Built once at task entry by indexing
     * the inputs by target class FQN; the patcher consults it per file.
     */
    public record PatchPlan(
            Map<String, Set<String>> injectedInterfacesByTarget,
            Map<String, List<ClassTweaker.Entry>> tweakerEntriesByOwner) {

        public boolean isEmpty() {
            return injectedInterfacesByTarget.isEmpty() && tweakerEntriesByOwner.isEmpty();
        }

        public Set<String> injectedInterfacesFor(String classFqn) {
            return injectedInterfacesByTarget.getOrDefault(classFqn, Set.of());
        }

        public List<ClassTweaker.Entry> tweakerEntriesFor(String classFqn) {
            return tweakerEntriesByOwner.getOrDefault(classFqn, List.of());
        }

        /**
         * Targeted classes across both edit sources. The patcher walks
         * the source JAR fully (every entry); this set is just used by
         * the task to emit a one-line summary of how many classes
         * received an edit.
         */
        public Set<String> targetedClasses() {
            Set<String> all = new LinkedHashSet<>();
            all.addAll(injectedInterfacesByTarget.keySet());
            all.addAll(tweakerEntriesByOwner.keySet());
            return all;
        }
    }

    /**
     * Build a {@link PatchPlan} from the two upstream data sources.
     *
     * @param interfaceToTargets {@code interface FQN → set of target
     *                           FQNs} as
     *                           {@link me.roundaround.allay.injections.InterfaceInjectionResolver}
     *                           produces. The patcher's internal index
     *                           is target-keyed, so this method inverts —
     *                           same shape Fabric's
     *                           {@link me.roundaround.allay.injections.FabricSourceManifestUpdater}
     *                           writes to the manifest. Names use either
     *                           dotted or slashed FQNs; both are
     *                           normalized to dotted form here.
     * @param classTweaker       parsed Class Tweaker (consumer +
     *                           library entries merged; may be null
     *                           when no consumer/library declares one).
     */
    public static PatchPlan plan(Map<String, ? extends Collection<String>> interfaceToTargets,
                                 ClassTweaker classTweaker) {
        Map<String, Set<String>> injectByTarget = new TreeMap<>();
        for (var entry : interfaceToTargets.entrySet()) {
            String iface = entry.getKey().replace('/', '.');
            for (String target : entry.getValue()) {
                String targetDotted = target.replace('/', '.');
                injectByTarget.computeIfAbsent(targetDotted, k -> new LinkedHashSet<>()).add(iface);
            }
        }
        Map<String, List<ClassTweaker.Entry>> byOwner = new TreeMap<>();
        if (classTweaker != null) {
            for (ClassTweaker.Entry e : classTweaker.entries()) {
                String owner = e.target().owner().replace('/', '.');
                byOwner.computeIfAbsent(owner, k -> new java.util.ArrayList<>()).add(e);
            }
        }
        return new PatchPlan(injectByTarget, byOwner);
    }
}
