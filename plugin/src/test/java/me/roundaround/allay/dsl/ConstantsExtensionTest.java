package me.roundaround.allay.dsl;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConstantsExtensionTest {

    private final Project project = ProjectBuilder.builder().build();

    private ConstantsExtension newExtension() {
        return project.getObjects().newInstance(ConstantsExtension.class);
    }

    @Test
    void disabledByDefaultUntilValueAdded() {
        ConstantsExtension ext = newExtension();
        assertFalse(ext.isEnabled(), "no values, no explicit setting → disabled");

        ext.put("FOO", 42);
        assertTrue(ext.isEnabled(), "adding a value implicitly enables");
    }

    @Test
    void explicitDisableOverridesAddedValues() {
        ConstantsExtension ext = newExtension();
        ext.put("FOO", 42);
        ext.setEnabled(false);
        assertFalse(ext.isEnabled(), "setEnabled(false) wins even when values were added");
    }

    @Test
    void explicitEnableHonoredWithNoValues() {
        ConstantsExtension ext = newExtension();
        ext.setEnabled(true);
        assertTrue(ext.isEnabled());
    }

    @Test
    void putAcceptsAllSupportedTypes() {
        ConstantsExtension ext = newExtension();
        ext.put("S", "hello");
        ext.put("I", 1);
        ext.put("L", 1L);
        ext.put("F", 1.0f);
        ext.put("D", 1.0d);
        ext.put("B", true);
        ext.put("BY", (byte) 1);
        ext.put("SH", (short) 1);
        ext.put("C", 'a');

        assertEquals(9, ext.getValues().size());
    }

    @Test
    void putRejectsUnsupportedTypes() {
        ConstantsExtension ext = newExtension();
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> ext.put("BAD", new Object()));
        assertTrue(ex.getMessage().contains("BAD"), "Error names the offending key: " + ex.getMessage());
    }

    @Test
    void putRejectsNullValue() {
        ConstantsExtension ext = newExtension();
        assertThrows(IllegalArgumentException.class, () -> ext.put("NULL", null));
    }

    @Test
    void putRejectsBlankKey() {
        ConstantsExtension ext = newExtension();
        assertThrows(IllegalArgumentException.class, () -> ext.put("", 1));
        assertThrows(IllegalArgumentException.class, () -> ext.put("   ", 1));
    }

    @Test
    void clearRemovesEntries() {
        ConstantsExtension ext = newExtension();
        ext.put("FOO", 1);
        ext.put("BAR", 2);
        ext.clear();
        assertEquals(Map.of(), ext.getValues());
        assertFalse(ext.isEnabled(), "after clear with no explicit setting → disabled again");
    }

    @Test
    void putAllValidatesEachEntry() {
        ConstantsExtension ext = newExtension();
        Map<String, Object> mixed = new java.util.LinkedHashMap<>();
        mixed.put("OK", 1);
        mixed.put("BAD", new Object());
        assertThrows(IllegalArgumentException.class, () -> ext.putAll(mixed));
    }
}
