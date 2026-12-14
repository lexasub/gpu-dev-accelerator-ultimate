/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.session

import com.gpudev.projectplugin.load.PluginStatus
import com.gpudev.projectplugin.manifest.PluginManifest
import com.gpudev.projectplugin.presets.PresetCatalog
import com.gpudev.projectplugin.presets.ProfilerPreset
import com.gpudev.projectplugin.presets.ProfilerTool
import com.gpudev.projectplugin.presets.RunPreset
import com.gpudev.projectplugin.validate.ValidationReport
import com.intellij.util.execution.ParametersListUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ProfilerPresetUiTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `loaded plugin with presets payload offers profiler ids`() {
        val dir = writePlugin(
            presets = """
                {
                  "runs": [{ "id": "run", "program": "bin/app" }],
                  "profilers": [
                    { "id": "ncu-run", "target": "run", "tool": "ncu", "ncuSet": "detailed" },
                    { "id": "nsys-run", "target": "run", "tool": "nsys", "nsysTrace": "cuda,osrt" }
                  ]
                }
            """.trimIndent()
        )

        val availability = PluginPresetSupport.fromStatus(status(dir, presets = "data/presets.json"))
        val available = assertInstanceOf(PluginPresetAvailability.Available::class.java, availability)

        assertEquals("Demo Plugin", available.pluginName)
        assertEquals(listOf("ncu-run", "nsys-run"), PluginPresetSupport.profilerIds(available))
    }

    @Test
    fun `plugin without presets payload yields no preset UI`() {
        val dir = writePlugin(presets = null)

        val availability = PluginPresetSupport.fromStatus(status(dir, presets = null))

        assertInstanceOf(PluginPresetAvailability.None::class.java, availability)
    }

    @Test
    fun `missing payload file yields an unavailable hint`() {
        val dir = writePlugin(presets = null)

        val availability = PluginPresetSupport.fromStatus(status(dir, presets = "data/missing.json"))

        val unavailable = assertInstanceOf(
            PluginPresetAvailability.Unavailable::class.java,
            availability
        )
        assertTrue(unavailable.hint.contains("missing"))
    }

    @Test
    fun `invalid payload yields an unavailable hint without throwing`() {
        val dir = writePlugin(presets = "{ not json")

        val availability = PluginPresetSupport.fromStatus(status(dir, presets = "data/presets.json"))

        val unavailable = assertInstanceOf(
            PluginPresetAvailability.Unavailable::class.java,
            availability
        )
        assertTrue(unavailable.hint.contains("invalid"))
    }

    @Test
    fun `payload without profiler presets yields an unavailable hint`() {
        val dir = writePlugin(presets = """{ "runs": [{ "id": "run", "program": "bin/app" }], "profilers": [] }""")

        val availability = PluginPresetSupport.fromStatus(status(dir, presets = "data/presets.json"))

        val unavailable = assertInstanceOf(
            PluginPresetAvailability.Unavailable::class.java,
            availability
        )
        assertTrue(unavailable.hint.contains("no profiler presets"))
    }

    @Test
    fun `unloaded plugin yields an unavailable hint`() {
        val dir = writePlugin(presets = null)

        val availability = PluginPresetSupport.fromStatus(null)

        assertInstanceOf(PluginPresetAvailability.None::class.java, availability)
        val loaded = PluginStatus(
            dir,
            manifest(presets = "data/presets.json"),
            ValidationReport(emptyList())
        ).copy(manifest = null)
        assertInstanceOf(
            PluginPresetAvailability.Unavailable::class.java,
            PluginPresetSupport.fromStatus(loaded)
        )
    }

    @Test
    fun `resolve prefills ncu tool program arguments working dir and set`() {
        val catalog = PresetCatalog(
            runs = listOf(RunPreset("run", "build/bin/app", listOf("--flag", "value with space"))),
            profilers = listOf(
                ProfilerPreset("ncu-run", "run", ProfilerTool.NCU, mapOf("ncuSet" to "detailed"))
            )
        )

        val result = PluginPresetSupport.resolvePrefill(catalog, "ncu-run", tempDir)
        val ok = assertInstanceOf(PluginPresetPrefillResult.Ok::class.java, result)

        assertEquals(ProfilerSessionTool.NCU, ok.tool)
        assertEquals(tempDir.resolve("build/bin/app").normalize().toString(), ok.executable)
        assertEquals(listOf("--flag", "value with space"), ParametersListUtil.parse(ok.arguments))
        assertEquals(tempDir.toString(), ok.workingDirectory)
        assertEquals("detailed", ok.ncuSet)
        assertEquals(null, ok.nsysTrace)
    }

    @Test
    fun `resolve prefills nsys tool and trace domains`() {
        val catalog = PresetCatalog(
            runs = listOf(RunPreset("run", "bin/app")),
            profilers = listOf(
                ProfilerPreset("nsys-run", "run", ProfilerTool.NSYS, mapOf("nsysTrace" to "cuda,osrt"))
            )
        )

        val result = PluginPresetSupport.resolvePrefill(catalog, "nsys-run", tempDir)
        val ok = assertInstanceOf(PluginPresetPrefillResult.Ok::class.java, result)

        assertEquals(ProfilerSessionTool.NSYS, ok.tool)
        assertEquals("cuda,osrt", ok.nsysTrace)
        assertEquals(null, ok.ncuSet)
        assertEquals("", ok.arguments)
        assertFalse(ok.programExists)
    }

    @Test
    fun `resolve failure is reported instead of thrown`() {
        val result = PluginPresetSupport.resolvePrefill(
            PresetCatalog(emptyList(), emptyList()),
            "absent",
            tempDir
        )

        val failed = assertInstanceOf(PluginPresetPrefillResult.Failed::class.java, result)
        assertTrue(failed.message.contains("absent"))
    }

    private fun writePlugin(presets: String?): Path {
        val dir = tempDir.resolve("plugin")
        Files.createDirectories(dir.resolve("data"))
        if (presets != null) Files.writeString(dir.resolve("data/presets.json"), presets)
        return dir
    }

    private fun manifest(presets: String?): PluginManifest = PluginManifest(
        id = "demo-plugin",
        name = "Demo Plugin",
        apiVersion = PluginManifest.API_VERSION,
        requiresGpuDev = null,
        provides = listOf("presets"),
        commands = emptyMap(),
        kernels = null,
        presets = presets,
        transport = null
    )

    private fun status(dir: Path, presets: String?): PluginStatus = PluginStatus(
        dir = dir,
        manifest = manifest(presets),
        report = ValidationReport(emptyList())
    )
}
