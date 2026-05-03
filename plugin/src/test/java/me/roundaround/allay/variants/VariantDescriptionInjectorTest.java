package me.roundaround.allay.variants;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class VariantDescriptionInjectorTest {

    @Test
    void injectsBeforeFooterOnSingleLineDescription() {
        String description = "My mod description. Built with Allay v0.1.0-SNAPSHOT.";
        String result = VariantDescriptionInjector.inject(description, "ALPHA");
        assertEquals("My mod description. Mod variant: ALPHA. Built with Allay v0.1.0-SNAPSHOT.",
                result);
    }

    @Test
    void preservesNewlineSeparatorsForMultilineDescriptions() {
        String description = "First line.\nSecond line.\nBuilt with Allay v0.1.0-SNAPSHOT.";
        String result = VariantDescriptionInjector.inject(description, "BETA");
        assertEquals(
                "First line.\nSecond line.\nMod variant: BETA.\nBuilt with Allay v0.1.0-SNAPSHOT.",
                result);
    }

    @Test
    void preservesCarriageReturnNewlineSeparators() {
        String description = "Windows-style.\r\nBuilt with Allay v0.1.0-SNAPSHOT.";
        String result = VariantDescriptionInjector.inject(description, "ALPHA");
        assertEquals(
                "Windows-style.\r\nMod variant: ALPHA.\r\nBuilt with Allay v0.1.0-SNAPSHOT.",
                result);
    }

    @Test
    void emptyDescriptionBecomesJustVariantLine() {
        assertEquals("Mod variant: ALPHA.", VariantDescriptionInjector.inject("", "ALPHA"));
        assertEquals("Mod variant: ALPHA.", VariantDescriptionInjector.inject(null, "ALPHA"));
    }

    @Test
    void noFooterAppendsVariantLineAtEnd() {
        String description = "User-only description.";
        String result = VariantDescriptionInjector.inject(description, "ALPHA");
        assertEquals("User-only description. Mod variant: ALPHA.", result);
    }

    @Test
    void footerAtStartOfDescription() {
        // No prose, footer is the entire description (the populateModResources case
        // when the consumer didn't write a description of their own).
        String description = "Built with Allay v0.1.0-SNAPSHOT.";
        String result = VariantDescriptionInjector.inject(description, "ALPHA");
        assertEquals("Mod variant: ALPHA. Built with Allay v0.1.0-SNAPSHOT.", result);
    }
}
