package me.roundaround.allay.dsl;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpExtensionTest {

    private final Project project = ProjectBuilder.builder().build();

    private GameTestExtension newGameTest() {
        return project.getObjects().newInstance(GameTestExtension.class);
    }

    @Test
    void mcpDefaultsMatchDesign() {
        McpExtension mcp = newGameTest().getMcp();

        assertEquals(25587, mcp.getPort().get());
        assertFalse(mcp.getAllowRemoteServers().get());
    }

    @Test
    void nestedDslActionConfiguresTheSameInstance() {
        GameTestExtension gametest = newGameTest();
        gametest.mcp(m -> m.getPort().set(0));

        assertEquals(0, gametest.getMcp().getPort().get());
    }

    @Test
    void inheritFromPropagatesMcpSettings() {
        GameTestExtension parent = newGameTest();
        GameTestExtension child = newGameTest();
        parent.getMcp().getPort().set(30000);
        parent.getMcp().getAllowRemoteServers().set(true);

        child.inheritFrom(parent);

        assertEquals(30000, child.getMcp().getPort().get());
        assertTrue(child.getMcp().getAllowRemoteServers().get());

        child.getMcp().getPort().set(25587);
        assertEquals(25587, child.getMcp().getPort().get());
    }
}
