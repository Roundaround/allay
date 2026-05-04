package me.roundaround.allay.injections;

import java.util.Collection;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Joins the per-file scan results into the {@code interface FQN → set of
 * target class FQNs} map that gets written into the source mod manifest
 * (SPEC §5.13).
 *
 * <p>The semantic the predecessor implements (and Allay preserves):
 * <ul>
 *   <li>An interface is a candidate for injection only if some source file
 *       declares it with {@code @InjectedInterface}.</li>
 *   <li>For each {@code @Mixin(Target.class)}-annotated class with one or
 *       more {@code implements} clauses, every {@code implements} entry
 *       that's also in the candidate set produces an
 *       {@code interface → target} edge.</li>
 *   <li>Mixin classes that lack {@code implements} or whose targets are
 *       missing contribute nothing — interface injection requires both
 *       sides of the contract.</li>
 * </ul>
 *
 * <p>Output order is alphabetical on both axes (TreeMap + TreeSet) so the
 * generated manifest section is stable across runs and across machines.
 */
public final class InterfaceInjectionResolver {

    private InterfaceInjectionResolver() {
    }

    public static TreeMap<String, TreeSet<String>> resolve(
            Collection<SourceFileScanner.ScanResult> scanned) {
        // First pass: collect the candidate interface set.
        TreeSet<String> injectedInterfaces = new TreeSet<>();
        for (SourceFileScanner.ScanResult sr : scanned) {
            if (sr.hasInjectedInterface() && !sr.className().isEmpty()) {
                injectedInterfaces.add(sr.className());
            }
        }

        // Second pass: walk every mixin file, intersect its implements list
        // against the candidate set, and emit one (interface → target) edge
        // per matching pair.
        TreeMap<String, TreeSet<String>> result = new TreeMap<>();
        for (SourceFileScanner.ScanResult sr : scanned) {
            Set<String> targets = sr.mixinTargets();
            Set<String> implementsList = sr.implementsClauses();
            if (targets.isEmpty() || implementsList.isEmpty()) {
                continue;
            }
            for (String iface : implementsList) {
                if (!injectedInterfaces.contains(iface)) {
                    continue;
                }
                result.computeIfAbsent(iface, k -> new TreeSet<>()).addAll(targets);
            }
        }
        return result;
    }
}
