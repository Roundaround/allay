package me.roundaround.allay.injections;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SourceFileScannerTest {

    @Test
    void emptyContentReturnsEmptyResult() {
        SourceFileScanner.ScanResult sr = SourceFileScanner.scan("");
        assertEquals("", sr.className());
        assertFalse(sr.hasInjectedInterface());
        assertTrue(sr.mixinTargets().isEmpty());
        assertTrue(sr.implementsClauses().isEmpty());
    }

    @Test
    void extractsFqnFromPackageAndClassDeclaration() {
        SourceFileScanner.ScanResult sr = SourceFileScanner.scan("""
                package com.example.testmod;

                public class Foo {}
                """);
        assertEquals("com.example.testmod.Foo", sr.className());
    }

    @Test
    void detectsInjectedInterfaceAnnotation() {
        SourceFileScanner.ScanResult sr = SourceFileScanner.scan("""
                package com.example.testmod;

                import me.roundaround.allay.api.InjectedInterface;

                @InjectedInterface
                public interface Mountable {
                    void mount();
                }
                """);
        assertTrue(sr.hasInjectedInterface());
        assertEquals("com.example.testmod.Mountable", sr.className());
    }

    @Test
    void doesNotFalseMatchSimilarlyNamedAnnotations() {
        SourceFileScanner.ScanResult sr = SourceFileScanner.scan("""
                package com.example.testmod;
                @InjectedInterfaceFoo
                public interface NotIt {}
                """);
        assertFalse(sr.hasInjectedInterface(),
                "Word boundary on @InjectedInterface — @InjectedInterfaceFoo doesn't count");
    }

    @Test
    void extractsMixinTargetWithFqn() {
        SourceFileScanner.ScanResult sr = SourceFileScanner.scan("""
                package com.example.testmod.mixin;
                @org.spongepowered.asm.mixin.Mixin(net.minecraft.entity.Entity.class)
                public class EntityMixin {}
                """);
        assertEquals(Set.of("net.minecraft.entity.Entity"), sr.mixinTargets());
    }

    @Test
    void extractsMixinTargetWithSimpleNameResolvedViaImport() {
        SourceFileScanner.ScanResult sr = SourceFileScanner.scan("""
                package com.example.testmod.mixin;

                import net.minecraft.entity.Entity;
                import org.spongepowered.asm.mixin.Mixin;

                @Mixin(Entity.class)
                public class EntityMixin {}
                """);
        assertEquals(Set.of("net.minecraft.entity.Entity"), sr.mixinTargets());
    }

    @Test
    void extractsMixinTargetWithValueEqualsForm() {
        SourceFileScanner.ScanResult sr = SourceFileScanner.scan("""
                package com.example.testmod.mixin;
                @Mixin(value = Entity.class)
                public class EntityMixin {}
                """);
        assertEquals(Set.of("com.example.testmod.mixin.Entity"), sr.mixinTargets(),
                "No import → simple name resolves to current package");
    }

    @Test
    void extractsMixinTargetWithBracedSetForm() {
        SourceFileScanner.ScanResult sr = SourceFileScanner.scan("""
                package com.example.testmod.mixin;

                import net.minecraft.entity.Entity;

                @Mixin({Entity.class, Object.class})
                public class EntityMixin {}
                """);
        // Predecessor only captures the FIRST entry; we match that behavior.
        assertEquals(Set.of("net.minecraft.entity.Entity"), sr.mixinTargets());
    }

    @Test
    void extractsImplementsList() {
        SourceFileScanner.ScanResult sr = SourceFileScanner.scan("""
                package com.example.testmod.mixin;

                import com.example.testmod.Mountable;
                import com.example.testmod.Edible;
                import net.minecraft.entity.Entity;
                import org.spongepowered.asm.mixin.Mixin;

                @Mixin(Entity.class)
                public abstract class EntityMixin implements Mountable, Edible {}
                """);
        assertEquals(Set.of("com.example.testmod.Mountable", "com.example.testmod.Edible"),
                sr.implementsClauses());
    }

    @Test
    void implementsListSurvivesExtendsClauseInBetween() {
        SourceFileScanner.ScanResult sr = SourceFileScanner.scan("""
                package com.example.testmod.mixin;

                import com.example.testmod.Mountable;
                import net.minecraft.entity.Entity;
                import net.minecraft.entity.LivingEntity;
                import org.spongepowered.asm.mixin.Mixin;

                @Mixin(Entity.class)
                public abstract class EntityMixin extends LivingEntity implements Mountable {}
                """);
        assertEquals(Set.of("com.example.testmod.Mountable"), sr.implementsClauses());
    }

    @Test
    void stripsGenericParametersFromImplements() {
        SourceFileScanner.ScanResult sr = SourceFileScanner.scan("""
                package com.example.testmod.mixin;

                import com.example.testmod.Mountable;
                import net.minecraft.entity.Entity;
                import org.spongepowered.asm.mixin.Mixin;

                @Mixin(Entity.class)
                public abstract class EntityMixin implements Mountable<String> {}
                """);
        assertEquals(Set.of("com.example.testmod.Mountable"), sr.implementsClauses(),
                "Generic <String> stripped from the resolved name");
    }

    @Test
    void noImportNoFqnFallsBackToCurrentPackage() {
        SourceFileScanner.ScanResult sr = SourceFileScanner.scan("""
                package com.example.testmod.mixin;

                @Mixin(Entity.class)
                public abstract class EntityMixin implements Mountable {}
                """);
        assertEquals(Set.of("com.example.testmod.mixin.Entity"), sr.mixinTargets());
        assertEquals(Set.of("com.example.testmod.mixin.Mountable"), sr.implementsClauses());
    }

    @Test
    void classKeywordInSubclassDoesNotFalseMatch() {
        SourceFileScanner.ScanResult sr = SourceFileScanner.scan("""
                package com.example.testmod;

                /**
                 * Injected onto every AbstractWidget subclass at runtime.
                 */
                public interface Mountable {}
                """);
        assertEquals("com.example.testmod.Mountable", sr.className(),
                "Word boundary on the keyword side of CLASS_PATTERN — "
                        + "'subclass at' in a comment must not resolve the class name to 'at'");
    }

    @Test
    void interfaceKeywordInsideWordDoesNotFalseMatch() {
        SourceFileScanner.ScanResult sr = SourceFileScanner.scan("""
                package com.example.testmod;

                // mentions the InjectedInterface annotation in prose
                public class Foo implements Bar {}
                """);
        assertEquals("com.example.testmod.Foo", sr.className(),
                "Word boundary keeps 'InjectedInterface' inside a comment from "
                        + "being mistaken for an 'interface InjectedInterface' declaration");
        assertEquals(Set.of("com.example.testmod.Bar"), sr.implementsClauses());
    }

    @Test
    void packageInfoFileWithNoTopLevelTypeIsIgnored() {
        SourceFileScanner.ScanResult sr = SourceFileScanner.scan("""
                @SuppressWarnings("nullness")
                package com.example.testmod;
                """);
        assertEquals("", sr.className(),
                "package-info.java has no class/interface/enum — yields empty class name");
    }
}
