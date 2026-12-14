/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.load

import com.gpudev.projectplugin.settings.ProjectPluginSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Exercises the pure loader against a real copy of the shipped project-plugin template,
 * including all three capabilities and both sample commands.
 */
class ProjectPluginLoaderIntegrationTest {

    @Test
    fun `attaching the shipped template loads all capabilities and commands`(@TempDir tempDir: Path) {
        val pluginDir = copyTemplate(locateTemplate(), tempDir.resolve("plugin"))
        val state = ProjectPluginSettings.State()
        val loader = ProjectPluginLoader()

        val status = loader.attach(state, pluginDir)

        assertTrue(status.loaded, "template must load: ${status.report.issues}")
        assertTrue(status.report.isValid)
        assertNotNull(status.manifest)
        val manifest = requireNotNull(status.manifest)
        assertEquals("example", manifest.id)
        assertEquals(setOf("kernels", "presets", "transport"), manifest.provides.toSet())
        assertEquals("data/kernels.json", manifest.kernels)
        assertEquals("data/presets.json", manifest.presets)
        assertEquals("data/transport.json", manifest.transport)
        assertEquals(setOf("hello", "transport-report"), manifest.commands.keys)
        assertEquals(pluginDir.toAbsolutePath().normalize().toString(), state.pluginDir)
        assertEquals(true, loader.status(state.pluginDir)?.loaded)
    }

    @Test
    fun `breaking a payload blocks loading and fixing it restores the plugin`(@TempDir tempDir: Path) {
        val pluginDir = copyTemplate(locateTemplate(), tempDir.resolve("plugin"))
        val state = ProjectPluginSettings.State()
        val loader = ProjectPluginLoader()
        assertTrue(loader.attach(state, pluginDir).loaded)

        val presetsPath = pluginDir.resolve("data").resolve("presets.json")
        val originalPresets = Files.readString(presetsPath)
        Files.delete(presetsPath)

        val broken = requireNotNull(loader.reload(state))
        assertFalse(broken.loaded)
        assertTrue(broken.report.hasErrors)
        assertTrue(
            broken.report.errors.any { it.path.contains("presets") },
            "expected an error path mentioning presets, got: ${broken.report.errors}"
        )
        assertFalse(loader.status(state.pluginDir)?.loaded ?: true)

        Files.writeString(presetsPath, originalPresets)
        val fixed = requireNotNull(loader.reload(state))
        assertTrue(fixed.loaded, "template must load again once restored: ${fixed.report.issues}")
        assertTrue(fixed.report.isValid)
        assertEquals(true, loader.status(state.pluginDir)?.loaded)
    }

    private fun copyTemplate(source: Path, target: Path): Path {
        Files.createDirectories(target)
        Files.walk(source).use { paths ->
            for (path in paths) {
                val destination = target.resolve(source.relativize(path).toString())
                if (Files.isDirectory(path)) {
                    Files.createDirectories(destination)
                } else {
                    Files.createDirectories(destination.parent)
                    Files.copy(path, destination, StandardCopyOption.REPLACE_EXISTING)
                }
            }
        }
        return target.toAbsolutePath().normalize()
    }

    private fun locateTemplate(): Path {
        val resource = requireNotNull(javaClass.getResource("/$TEMPLATE_ROOT/plugin.json")) {
            "the packaged template resource /$TEMPLATE_ROOT/plugin.json is missing"
        }
        val packaged = runCatching { Path.of(resource.toURI()) }.getOrNull()
        val source = packaged?.parent ?: Path.of("src/main/resources/$TEMPLATE_ROOT")
        assertTrue(Files.isDirectory(source), "template directory not found at $source")
        return source
    }

    private companion object {
        const val TEMPLATE_ROOT = "project-plugin-template"
    }
}
