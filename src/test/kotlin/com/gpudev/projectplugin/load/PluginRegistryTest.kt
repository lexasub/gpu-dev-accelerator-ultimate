/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.load

import com.gpudev.projectplugin.manifest.PluginManifest
import com.gpudev.projectplugin.model.Severity
import com.gpudev.projectplugin.model.ValidationIssue
import com.gpudev.projectplugin.validate.ValidationReport
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

class PluginRegistryTest {
    @Test
    fun `attach exposes status and keys until detach removes them`() {
        val registry = PluginRegistry()
        val status = status("/plugins/demo")

        registry.attach("demo", status)

        assertEquals(status, registry.status("demo"))
        assertEquals(setOf("demo"), registry.keys())

        registry.detach("demo")

        assertNull(registry.status("demo"))
        assertTrue(registry.keys().isEmpty())
    }

    @Test
    fun `detaching an unknown key is a no-op`() {
        val registry = PluginRegistry()
        registry.attach("demo", status("/plugins/demo"))

        registry.detach("ghost")

        assertEquals(setOf("demo"), registry.keys())
    }

    @Test
    fun `attach replaces an existing entry for the same key`() {
        val registry = PluginRegistry()
        val first = status("/plugins/old")
        val second = status("/plugins/new")

        registry.attach("demo", first)
        registry.attach("demo", second)

        assertEquals(second, registry.status("demo"))
        assertEquals(setOf("demo"), registry.keys())
    }

    @Test
    fun `two keys stay isolated`() {
        val registry = PluginRegistry()
        val alpha = status("/plugins/alpha")
        val beta = status("/plugins/beta")

        registry.attach("alpha", alpha)
        registry.attach("beta", beta)
        registry.detach("alpha")

        assertNull(registry.status("alpha"))
        assertEquals(beta, registry.status("beta"))
        assertEquals(setOf("beta"), registry.keys())
    }

    @Test
    fun `keys returns a snapshot that later attaches do not modify`() {
        val registry = PluginRegistry()
        registry.attach("alpha", status("/plugins/alpha"))
        val snapshot = registry.keys()

        registry.attach("beta", status("/plugins/beta"))

        assertEquals(setOf("alpha"), snapshot)
        assertEquals(setOf("alpha", "beta"), registry.keys())
    }

    @Test
    fun `clear empties the registry`() {
        val registry = PluginRegistry()
        registry.attach("alpha", status("/plugins/alpha"))
        registry.attach("beta", status("/plugins/beta"))

        registry.clear()

        assertTrue(registry.keys().isEmpty())
        assertNull(registry.status("alpha"))
    }

    @Test
    fun `loaded requires a manifest and a valid report`() {
        assertTrue(status("/plugins/demo").loaded)
        assertFalse(status("/plugins/demo", manifest = null).loaded)
        assertFalse(waitingStatus("/plugins/demo").loaded)
    }

    private fun status(dir: String, manifest: PluginManifest? = demoManifest()): PluginStatus =
        PluginStatus(Path.of(dir), manifest, ValidationReport(emptyList()))

    private fun demoManifest(id: String = "demo"): PluginManifest = PluginManifest(
        id = id,
        name = "Demo plugin",
        apiVersion = PluginManifest.API_VERSION,
        requiresGpuDev = null,
        provides = listOf("commands"),
        commands = emptyMap(),
        kernels = null,
        presets = null,
        transport = null
    )

    private fun waitingStatus(dir: String): PluginStatus {
        val issues = listOf(ValidationIssue(Severity.ERROR, PluginManifest.FILE_NAME, "id is missing"))
        return PluginStatus(Path.of(dir), null, ValidationReport(issues))
    }
}
