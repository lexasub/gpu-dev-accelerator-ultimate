/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.load

import com.gpudev.projectplugin.settings.ProjectPluginSettings
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ProjectPluginServiceTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `attach loads valid plugin and stores directory`() {
        val pluginDir = writeValidPlugin(tempDir.resolve("plugin"))
        val state = ProjectPluginSettings.State()
        val loader = ProjectPluginLoader()

        val status = loader.attach(state, pluginDir)

        org.junit.jupiter.api.Assertions.assertTrue(status.loaded)
        org.junit.jupiter.api.Assertions.assertEquals("demo-plugin", status.manifest?.id)
        org.junit.jupiter.api.Assertions.assertTrue(status.report.isValid)
        org.junit.jupiter.api.Assertions.assertEquals(pluginDir.toAbsolutePath().normalize().toString(), state.pluginDir)
        org.junit.jupiter.api.Assertions.assertEquals(true, loader.status(state.pluginDir)?.loaded)
        org.junit.jupiter.api.Assertions.assertEquals(pluginDir.toAbsolutePath().normalize(), loader.pluginDir(state.pluginDir))
    }

    @Test
    fun `detach clears settings and status`() {
        val pluginDir = writeValidPlugin(tempDir.resolve("plugin"))
        val state = ProjectPluginSettings.State()
        val loader = ProjectPluginLoader()
        loader.attach(state, pluginDir)

        loader.detach(state)

        org.junit.jupiter.api.Assertions.assertNull(state.pluginDir)
        org.junit.jupiter.api.Assertions.assertNull(loader.status(null))
        org.junit.jupiter.api.Assertions.assertNull(loader.pluginDir(null))
    }

    @Test
    fun `reload rereads manifest from disk`() {
        val pluginDir = writeValidPlugin(tempDir.resolve("plugin"))
        val state = ProjectPluginSettings.State()
        val loader = ProjectPluginLoader()
        loader.attach(state, pluginDir)

        Files.writeString(
            pluginDir.resolve("plugin.json"),
            """
            {
              "id": "demo-plugin",
              "name": "Renamed Plugin",
              "apiVersion": 1,
              "provides": [],
              "commands": {
                "run": {
                  "argv": ["echo", "hi"],
                  "workdir": ".",
                  "timeoutMs": 1000
                }
              }
            }
            """.trimIndent()
        )

        val reloaded = loader.reload(state)

        org.junit.jupiter.api.Assertions.assertNotNull(reloaded)
        org.junit.jupiter.api.Assertions.assertTrue(reloaded!!.loaded)
        org.junit.jupiter.api.Assertions.assertEquals("Renamed Plugin", reloaded.manifest?.name)
        org.junit.jupiter.api.Assertions.assertEquals("Renamed Plugin", loader.status(state.pluginDir)?.manifest?.name)
    }

    @Test
    fun `invalid directory reports not loaded status`() {
        val missingDir = tempDir.resolve("missing")
        val state = ProjectPluginSettings.State()
        val loader = ProjectPluginLoader()

        val status = loader.attach(state, missingDir)

        org.junit.jupiter.api.Assertions.assertFalse(status.loaded)
        org.junit.jupiter.api.Assertions.assertNull(status.manifest)
        org.junit.jupiter.api.Assertions.assertTrue(status.report.hasErrors)
        org.junit.jupiter.api.Assertions.assertEquals(missingDir.toAbsolutePath().normalize().toString(), state.pluginDir)
        org.junit.jupiter.api.Assertions.assertEquals(false, loader.status(state.pluginDir)?.loaded)
    }

    @Test
    fun `reload without configured plugin returns null`() {
        val loader = ProjectPluginLoader()

        val reloaded = loader.reload(ProjectPluginSettings.State())

        org.junit.jupiter.api.Assertions.assertNull(reloaded)
    }

    private fun writeValidPlugin(dir: Path): Path {
        Files.createDirectories(dir)
        Files.writeString(
            dir.resolve("plugin.json"),
            """
            {
              "id": "demo-plugin",
              "name": "Demo Plugin",
              "apiVersion": 1,
              "provides": [],
              "commands": {
                "run": {
                  "argv": ["echo", "hello"],
                  "workdir": ".",
                  "timeoutMs": 1000
                }
              }
            }
            """.trimIndent()
        )
        return dir.toAbsolutePath().normalize()
    }
}
