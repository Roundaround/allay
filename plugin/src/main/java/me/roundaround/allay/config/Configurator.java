package me.roundaround.allay.config;

import org.gradle.api.Project;

/**
 * Single-responsibility unit of plugin setup (SPEC §2.2). Implementations
 * register tasks, extensions, repositories, dependencies, and lazy
 * providers. They MUST NOT perform I/O, open jars, or realize task inputs
 * at configuration time — that work belongs in tasks.
 */
public interface Configurator {
    void apply(Project project);
}
