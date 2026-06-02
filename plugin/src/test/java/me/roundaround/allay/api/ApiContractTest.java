package me.roundaround.allay.api;

import org.junit.jupiter.api.Test;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the wire-level shape of every public API annotation so that any
 * change — target set, retention, member name, member type, or declared
 * constants — fails the build. SPEC §7 requires ABI stability across
 * non-major plugin releases; a failure here means the change must coincide
 * with a major version bump.
 */
class ApiContractTest {

    @Test
    void entrypoint_descriptorIsLocked() {
        assertTargetEquals(Entrypoint.class, ElementType.TYPE, ElementType.METHOD, ElementType.FIELD);
        assertRetentionEquals(Entrypoint.class, RetentionPolicy.CLASS);
        assertMembersEqual(Entrypoint.class, "value:java.lang.String");

        assertEquals("main", Entrypoint.MAIN);
        assertEquals("client", Entrypoint.CLIENT);
        assertEquals("server", Entrypoint.SERVER);
        assertEquals("preLaunch", Entrypoint.PRE_LAUNCH);
        assertEquals("modmenu", Entrypoint.MOD_MENU);
    }

    @Test
    void mixinEnv_descriptorIsLocked() {
        assertTargetEquals(MixinEnv.class, ElementType.TYPE);
        assertRetentionEquals(MixinEnv.class, RetentionPolicy.CLASS);
        assertMembersEqual(MixinEnv.class, "value:me.roundaround.allay.api.MixinEnv$Env");

        Set<String> envNames = new LinkedHashSet<>();
        for (MixinEnv.Env env : MixinEnv.Env.values()) {
            envNames.add(env.name());
        }
        assertEquals(Set.of("COMMON", "CLIENT", "SERVER"), envNames);
    }

    @Test
    void injectedInterface_descriptorIsLocked() {
        assertTargetEquals(InjectedInterface.class, ElementType.TYPE);
        assertRetentionEquals(InjectedInterface.class, RetentionPolicy.CLASS);
        assertMembersEqual(InjectedInterface.class /* no members */);
    }

    @Test
    void dataGen_descriptorIsLocked() {
        assertTargetEquals(DataGen.class, ElementType.TYPE);
        assertRetentionEquals(DataGen.class, RetentionPolicy.CLASS);
        assertMembersEqual(DataGen.class /* no members */);
    }

    private static void assertTargetEquals(Class<?> annotation, ElementType... expected) {
        Target target = annotation.getAnnotation(Target.class);
        assertNotNull(target, annotation.getName() + " is missing @Target");
        assertEquals(Set.of(expected), Set.of(target.value()),
                annotation.getName() + " @Target changed (ABI break)");
    }

    private static void assertRetentionEquals(Class<?> annotation, RetentionPolicy expected) {
        Retention retention = annotation.getAnnotation(Retention.class);
        assertNotNull(retention, annotation.getName() + " is missing @Retention");
        assertEquals(expected, retention.value(),
                annotation.getName() + " @Retention changed (ABI break)");
    }

    private static void assertMembersEqual(Class<?> annotation, String... expected) {
        Set<String> actual = new LinkedHashSet<>();
        for (Method m : annotation.getDeclaredMethods()) {
            actual.add(m.getName() + ":" + m.getReturnType().getName());
        }
        assertEquals(new LinkedHashSet<>(Arrays.asList(expected)), actual,
                annotation.getName() + " members changed (ABI break)");
        assertTrue(annotation.isAnnotation(),
                annotation.getName() + " stopped being an annotation type");
    }
}
