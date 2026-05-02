package me.roundaround.allay;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

class AllayPluginTest {
    @Test
    void pluginAppliesCleanly() {
        Project project = ProjectBuilder.builder().build();
        assertDoesNotThrow(() -> project.getPlugins().apply("me.roundaround.allay"));
    }
}
