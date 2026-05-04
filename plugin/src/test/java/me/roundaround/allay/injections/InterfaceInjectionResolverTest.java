package me.roundaround.allay.injections;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InterfaceInjectionResolverTest {

    @Test
    void emptyInputProducesEmptyResult() {
        TreeMap<String, TreeSet<String>> result =
                InterfaceInjectionResolver.resolve(List.of());
        assertTrue(result.isEmpty());
    }

    @Test
    void resolvesMixinTargetForInterfaceMarkedInjected() {
        SourceFileScanner.ScanResult iface = new SourceFileScanner.ScanResult(
                "com.example.testmod.Mountable", true, Set.of(), Set.of());
        SourceFileScanner.ScanResult mixin = new SourceFileScanner.ScanResult(
                "com.example.testmod.mixin.EntityMixin", false,
                Set.of("net.minecraft.entity.Entity"),
                Set.of("com.example.testmod.Mountable"));

        TreeMap<String, TreeSet<String>> result =
                InterfaceInjectionResolver.resolve(List.of(iface, mixin));

        assertEquals(1, result.size());
        assertEquals(new TreeSet<>(Set.of("net.minecraft.entity.Entity")),
                result.get("com.example.testmod.Mountable"));
    }

    @Test
    void mixinWithoutImplementsContributesNothing() {
        SourceFileScanner.ScanResult iface = new SourceFileScanner.ScanResult(
                "com.example.testmod.Mountable", true, Set.of(), Set.of());
        SourceFileScanner.ScanResult mixin = new SourceFileScanner.ScanResult(
                "com.example.testmod.mixin.EntityMixin", false,
                Set.of("net.minecraft.entity.Entity"),
                Set.of()); // no implements

        TreeMap<String, TreeSet<String>> result =
                InterfaceInjectionResolver.resolve(List.of(iface, mixin));

        assertTrue(result.isEmpty(),
                "An @Mixin without implements doesn't inject anything");
    }

    @Test
    void mixinImplementingNonInjectedInterfaceContributesNothing() {
        SourceFileScanner.ScanResult mixin = new SourceFileScanner.ScanResult(
                "com.example.testmod.mixin.EntityMixin", false,
                Set.of("net.minecraft.entity.Entity"),
                Set.of("com.example.testmod.Mountable"));
        // No @InjectedInterface declaration anywhere — Mountable is not a candidate.

        TreeMap<String, TreeSet<String>> result =
                InterfaceInjectionResolver.resolve(List.of(mixin));

        assertTrue(result.isEmpty(),
                "Implements clause referencing a non-injected interface contributes nothing");
    }

    @Test
    void multipleMixinsOnSameInterfaceUnionTheirTargets() {
        SourceFileScanner.ScanResult iface = new SourceFileScanner.ScanResult(
                "com.example.testmod.Mountable", true, Set.of(), Set.of());
        SourceFileScanner.ScanResult mixinA = new SourceFileScanner.ScanResult(
                "com.example.testmod.mixin.EntityMixin", false,
                Set.of("net.minecraft.entity.Entity"),
                Set.of("com.example.testmod.Mountable"));
        SourceFileScanner.ScanResult mixinB = new SourceFileScanner.ScanResult(
                "com.example.testmod.mixin.LivingEntityMixin", false,
                Set.of("net.minecraft.entity.LivingEntity"),
                Set.of("com.example.testmod.Mountable"));

        TreeMap<String, TreeSet<String>> result =
                InterfaceInjectionResolver.resolve(List.of(iface, mixinA, mixinB));

        assertEquals(new TreeSet<>(Set.of(
                        "net.minecraft.entity.Entity",
                        "net.minecraft.entity.LivingEntity")),
                result.get("com.example.testmod.Mountable"));
    }

    @Test
    void mixinImplementingMultipleInjectedInterfacesProducesEdgePerPair() {
        SourceFileScanner.ScanResult ifaceA = new SourceFileScanner.ScanResult(
                "com.example.testmod.Mountable", true, Set.of(), Set.of());
        SourceFileScanner.ScanResult ifaceB = new SourceFileScanner.ScanResult(
                "com.example.testmod.Edible", true, Set.of(), Set.of());
        SourceFileScanner.ScanResult mixin = new SourceFileScanner.ScanResult(
                "com.example.testmod.mixin.EntityMixin", false,
                Set.of("net.minecraft.entity.Entity"),
                Set.of("com.example.testmod.Mountable", "com.example.testmod.Edible"));

        TreeMap<String, TreeSet<String>> result =
                InterfaceInjectionResolver.resolve(List.of(ifaceA, ifaceB, mixin));

        assertEquals(2, result.size());
        assertEquals(new TreeSet<>(Set.of("net.minecraft.entity.Entity")),
                result.get("com.example.testmod.Mountable"));
        assertEquals(new TreeSet<>(Set.of("net.minecraft.entity.Entity")),
                result.get("com.example.testmod.Edible"));
    }

    @Test
    void mixinImplementingMixOfInjectedAndNonInjectedFiltersOnlyTheInjected() {
        SourceFileScanner.ScanResult iface = new SourceFileScanner.ScanResult(
                "com.example.testmod.Mountable", true, Set.of(), Set.of());
        SourceFileScanner.ScanResult mixin = new SourceFileScanner.ScanResult(
                "com.example.testmod.mixin.EntityMixin", false,
                Set.of("net.minecraft.entity.Entity"),
                Set.of("com.example.testmod.Mountable",
                        "com.example.testmod.NotInjected"));

        TreeMap<String, TreeSet<String>> result =
                InterfaceInjectionResolver.resolve(List.of(iface, mixin));

        assertEquals(1, result.size());
        assertTrue(result.containsKey("com.example.testmod.Mountable"));
        assertTrue(!result.containsKey("com.example.testmod.NotInjected"));
    }

    @Test
    void multipleMixinTargetsAllReceiveTheInterfaceEdge() {
        SourceFileScanner.ScanResult iface = new SourceFileScanner.ScanResult(
                "com.example.testmod.Mountable", true, Set.of(), Set.of());
        SourceFileScanner.ScanResult mixin = new SourceFileScanner.ScanResult(
                "com.example.testmod.mixin.EntityMixin", false,
                Set.of("net.minecraft.entity.Entity", "net.minecraft.entity.LivingEntity"),
                Set.of("com.example.testmod.Mountable"));

        TreeMap<String, TreeSet<String>> result =
                InterfaceInjectionResolver.resolve(List.of(iface, mixin));

        assertEquals(new TreeSet<>(Set.of(
                        "net.minecraft.entity.Entity",
                        "net.minecraft.entity.LivingEntity")),
                result.get("com.example.testmod.Mountable"));
    }

    @Test
    void outputIsAlphabeticallyOrderedOnBothAxes() {
        SourceFileScanner.ScanResult ifaceB = new SourceFileScanner.ScanResult(
                "com.example.testmod.B", true, Set.of(), Set.of());
        SourceFileScanner.ScanResult ifaceA = new SourceFileScanner.ScanResult(
                "com.example.testmod.A", true, Set.of(), Set.of());
        SourceFileScanner.ScanResult mixin = new SourceFileScanner.ScanResult(
                "com.example.testmod.mixin.M", false,
                Set.of("net.minecraft.Z", "net.minecraft.A"),
                Set.of("com.example.testmod.B", "com.example.testmod.A"));

        TreeMap<String, TreeSet<String>> result =
                InterfaceInjectionResolver.resolve(List.of(ifaceB, ifaceA, mixin));

        // TreeMap key iteration is alphabetical: A then B.
        assertEquals(List.of("com.example.testmod.A", "com.example.testmod.B"),
                List.copyOf(result.keySet()));
        // TreeSet value iteration is alphabetical: net.minecraft.A then net.minecraft.Z.
        assertEquals(List.of("net.minecraft.A", "net.minecraft.Z"),
                List.copyOf(result.get("com.example.testmod.A")));
    }
}
