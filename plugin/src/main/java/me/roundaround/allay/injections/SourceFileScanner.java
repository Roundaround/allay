package me.roundaround.allay.injections;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lightweight regex-based scanner for the source-tree pass that powers
 * {@code updateInterfaceInjections} (SPEC §5.13). Intentionally NOT a
 * proper Java parser — it just extracts the bits of structural info the
 * resolver needs:
 *
 * <ul>
 *   <li>Package + simple class name (joined into a FQN).</li>
 *   <li>Whether the class carries {@code @InjectedInterface}.</li>
 *   <li>{@code @Mixin(...)} targets (one or more).</li>
 *   <li>{@code implements ...} clauses on the same class.</li>
 *   <li>{@code import} declarations, used to resolve simple names back to
 *       FQNs in the targets / implements lists.</li>
 * </ul>
 *
 * <p>The cost of going regex-only is that pathological source layouts can
 * fool it (e.g. a class spread across multiple lines with comments
 * splitting the {@code implements} keyword). That's the same trade-off
 * the predecessor made and the SPEC explicitly endorses ("simple regexes").
 *
 * <p>Pure string in / record out — no I/O, so the unit tests can drive
 * every edge case from inline source snippets without filesystem fixtures.
 */
public final class SourceFileScanner {

    // ^[ws] anchors at line start (any leading whitespace) so a class
    // declaration nested inside a /* ... */ comment isn't mistaken for the
    // top-level package. Multiline mode flips ^ to mean line-start.
    private static final Pattern PACKAGE_PATTERN =
            Pattern.compile("^\\s*package\\s+([\\w.]+)\\s*;", Pattern.MULTILINE);

    /**
     * Matches the FIRST top-level class/interface/enum declaration. Source
     * files with multiple top-level declarations are rare in modern Java
     * and the resolver only cares about the public one anyway.
     *
     * <p>Word boundaries on the keyword side ({@code \b(?:class|...) \b})
     * prevent false matches against substrings like {@code subclass} in
     * comments — a javadoc fragment such as "every AbstractWidget
     * subclass at runtime" would otherwise resolve the class name to
     * {@code at}.
     */
    private static final Pattern CLASS_PATTERN =
            Pattern.compile("\\b(?:class|interface|enum)\\b\\s+(\\w+)");

    /**
     * {@code @Mixin(SomeClass.class)} or {@code @Mixin(value = SomeClass.class)}
     * or {@code @Mixin({A.class, B.class})}. Also handles the FQN-annotation
     * form {@code @org.spongepowered.asm.mixin.Mixin(...)} via the optional
     * leading package prefix. The capture group only grabs the FIRST target —
     * multi-target mixins are unusual and supporting all is a follow-up if a
     * real case appears.
     *
     * <p>Word-boundary anchor on {@code Mixin} so it doesn't false-match
     * something like {@code @MyMixin}.
     */
    private static final Pattern MIXIN_TARGET_PATTERN = Pattern.compile(
            "@(?:[\\w.]+\\.)?Mixin\\b\\s*\\(\\s*(?:value\\s*=\\s*)?(?:\\{\\s*)?([\\w.]+)\\.class");

    /**
     * Greedy enough to handle the common {@code class Foo extends Bar
     * implements A, B<T>}. Generic parameters in {@code implements} get
     * stripped later via a regex on the captured list.
     *
     * <p>Word boundary on the keyword side — same rationale as
     * {@link #CLASS_PATTERN}.
     */
    private static final Pattern IMPLEMENTS_PATTERN = Pattern.compile(
            "\\b(?:class|interface)\\b\\s+\\w+(?:\\s+extends\\s+[\\w.<>,\\s]+)?\\s+implements\\s+([\\w.<>,\\s]+)\\s*\\{");

    /**
     * The annotation can appear with or without parentheses; just the name
     * presence is what matters. Word boundary so we don't false-match
     * {@code @InjectedInterfaceFoo}.
     */
    private static final Pattern INJECTED_INTERFACE_PATTERN =
            Pattern.compile("@InjectedInterface\\b");

    private SourceFileScanner() {
    }

    /**
     * Result of scanning one Java source file. {@code className} is empty
     * when no top-level type declaration was found (e.g. an empty file or
     * a {@code package-info.java}).
     *
     * <p>{@code mixinTargets} and {@code implementsClauses} are FQN-resolved
     * — simple names are matched against the file's imports first, then
     * fall back to the file's own package. Same resolution rule as javac's
     * "if it's not in an explicit import, it's in the current package".
     */
    public record ScanResult(
            String className,
            boolean hasInjectedInterface,
            Set<String> mixinTargets,
            Set<String> implementsClauses) {
    }

    public static ScanResult scan(String content) {
        if (content == null || content.isBlank()) {
            return new ScanResult("", false, Set.of(), Set.of());
        }

        String packageName = "";
        Matcher pkgM = PACKAGE_PATTERN.matcher(content);
        if (pkgM.find()) {
            packageName = pkgM.group(1);
        }

        String className = "";
        Matcher classM = CLASS_PATTERN.matcher(content);
        if (classM.find()) {
            className = packageName.isEmpty()
                    ? classM.group(1)
                    : packageName + "." + classM.group(1);
        }

        if (className.isEmpty()) {
            return new ScanResult("", false, Set.of(), Set.of());
        }

        boolean hasInjected = INJECTED_INTERFACE_PATTERN.matcher(content).find();

        Set<String> mixinTargets = new LinkedHashSet<>();
        Matcher mixinM = MIXIN_TARGET_PATTERN.matcher(content);
        while (mixinM.find()) {
            mixinTargets.add(resolveSimpleName(mixinM.group(1), content, packageName));
        }

        Set<String> implementsClauses = new LinkedHashSet<>();
        Matcher implM = IMPLEMENTS_PATTERN.matcher(content);
        if (implM.find()) {
            String list = implM.group(1);
            for (String iface : list.split(",")) {
                // Strip generic parameters: "Foo<T>" → "Foo".
                String trimmed = iface.trim().replaceAll("<.*>", "");
                if (!trimmed.isEmpty()) {
                    implementsClauses.add(resolveSimpleName(trimmed, content, packageName));
                }
            }
        }

        return new ScanResult(className, hasInjected, mixinTargets, implementsClauses);
    }

    /**
     * Resolve a possibly-simple name to a fully-qualified one against the
     * file's imports + package. Already-FQN names (containing a dot) pass
     * through. Java built-ins like {@code String} or {@code Object}
     * normally don't appear in mixin targets / injected interfaces, but if
     * they do we'd resolve them to {@code packageName.String} — wrong but
     * harmless (no such interface ever exists, so the resolver drops it).
     */
    private static String resolveSimpleName(String name, String content, String packageName) {
        if (name.contains(".")) {
            return name;
        }
        // Look for an explicit import that ends in `.{name};`.
        Pattern importPattern = Pattern.compile(
                "import\\s+([\\w.]+\\." + Pattern.quote(name) + ")\\s*;");
        Matcher importM = importPattern.matcher(content);
        if (importM.find()) {
            return importM.group(1);
        }
        return packageName.isEmpty() ? name : packageName + "." + name;
    }
}
