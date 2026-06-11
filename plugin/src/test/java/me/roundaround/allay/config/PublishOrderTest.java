package me.roundaround.allay.config;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class PublishOrderTest {

    private static final List<String> ORDER = List.of("forge", "neoforge", "fabric");

    @Test
    void eachLoaderUploadsAfterItsPredecessor() {
        assertEquals("forge", ModHostingPublishingConfigurator.previousLoaderId("neoforge", ORDER));
        assertEquals("neoforge", ModHostingPublishingConfigurator.previousLoaderId("fabric", ORDER),
                "fabric waits for neoforge → fabric uploads last (newest)");
    }

    @Test
    void firstLoaderHasNoPredecessor() {
        assertNull(ModHostingPublishingConfigurator.previousLoaderId("forge", ORDER));
    }

    @Test
    void loaderNotInOrderIsUnordered() {
        assertNull(ModHostingPublishingConfigurator.previousLoaderId("quilt", ORDER));
        assertNull(ModHostingPublishingConfigurator.previousLoaderId("fabric", List.of("fabric")));
    }

    @Test
    void reversedOrderFlipsThePredecessor() {
        List<String> reversed = List.of("fabric", "neoforge", "forge");
        assertEquals("neoforge", ModHostingPublishingConfigurator.previousLoaderId("forge", reversed),
                "with a fabric-first order, forge uploads last");
        assertNull(ModHostingPublishingConfigurator.previousLoaderId("fabric", reversed));
    }
}
