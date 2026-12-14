/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.presets

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class PresetPrefillTest {

    @TempDir
    lateinit var projectRoot: Path

    private fun catalog(
        runs: List<RunPreset>,
        profilers: List<ProfilerPreset>
    ): PresetCatalog = PresetCatalog(runs, profilers)

    @Test
    fun `resolves target run with tool options and existing program`() {
        val binary = projectRoot.resolve("build/bin/example-runner")
        Files.createDirectories(binary.parent)
        Files.writeString(binary, "binary")
        val run = RunPreset(
            id = "run-once",
            program = "build/bin/example-runner",
            args = listOf("--once", "--max-tokens", "8")
        )
        val profiler = ProfilerPreset(
            id = "ncu-run-once",
            target = "run-once",
            tool = ProfilerTool.NCU,
            options = mapOf("ncuSet" to "detailed")
        )

        val result = PresetPrefill.resolve(
            catalog(listOf(run), listOf(profiler)),
            "ncu-run-once",
            projectRoot
        )

        val ok = result as PresetPrefillResult.Ok
        assertEquals(profiler, ok.profiler)
        assertEquals(run, ok.run)
        assertEquals(binary.normalize(), ok.program)
        assertEquals(listOf("--once", "--max-tokens", "8"), ok.args)
        assertEquals("ncu", ok.toolName)
        assertEquals(mapOf("ncuSet" to "detailed"), ok.options)
        assertTrue(ok.programExists)
    }

    @Test
    fun `normalizes relative program against project root`() {
        val profiler = ProfilerPreset(id = "p", target = "r", tool = ProfilerTool.NCU)
        val run = RunPreset(id = "r", program = "bin/../bin/app")

        val ok = PresetPrefill.resolve(
            catalog(listOf(run), listOf(profiler)),
            "p",
            projectRoot
        ) as PresetPrefillResult.Ok

        assertEquals(projectRoot.resolve("bin/app").normalize(), ok.program)
        assertFalse(ok.programExists)
    }

    @Test
    fun `preserves absolute program path`() {
        val absolute = projectRoot.resolve("tools/runner").toAbsolutePath().normalize()
        val profiler = ProfilerPreset(id = "p", target = "r", tool = ProfilerTool.NSYS)
        val run = RunPreset(id = "r", program = absolute.toString())

        val ok = PresetPrefill.resolve(
            catalog(listOf(run), listOf(profiler)),
            "p",
            projectRoot.resolve("other")
        ) as PresetPrefillResult.Ok

        assertEquals(absolute, ok.program)
        assertFalse(ok.programExists)
    }

    @Test
    fun `fails when target run is missing`() {
        val profiler = ProfilerPreset(id = "p", target = "missing", tool = ProfilerTool.NCU)
        val result = PresetPrefill.resolve(
            PresetCatalog(emptyList(), listOf(profiler)),
            "p",
            projectRoot
        )

        val failed = result as PresetPrefillResult.Failed
        assertTrue(failed.message.contains("missing"))
    }

    @Test
    fun `fails when profiler is unknown`() {
        val result = PresetPrefill.resolve(
            PresetCatalog(emptyList(), emptyList()),
            "nope",
            projectRoot
        )

        val failed = result as PresetPrefillResult.Failed
        assertTrue(failed.message.contains("nope"))
    }

    @Test
    fun `passes through nsysTrace option and empty args`() {
        val profiler = ProfilerPreset(
            id = "nsys-run-once",
            target = "run-once",
            tool = ProfilerTool.NSYS,
            options = mapOf("nsysTrace" to "cuda,osrt")
        )
        val run = RunPreset(id = "run-once", program = "bin/app")

        val ok = PresetPrefill.resolve(
            catalog(listOf(run), listOf(profiler)),
            "nsys-run-once",
            projectRoot
        ) as PresetPrefillResult.Ok

        assertEquals("nsys", ok.toolName)
        assertEquals(mapOf("nsysTrace" to "cuda,osrt"), ok.options)
        assertEquals(emptyList<String>(), ok.args)
    }

    @Test
    fun `fails gracefully on blank program and handles blank args`() {
        val profiler = ProfilerPreset(id = "p", target = "r", tool = ProfilerTool.NCU)
        val blankRun = RunPreset(id = "r", program = "   ")

        val failed = PresetPrefill.resolve(
            catalog(listOf(blankRun), listOf(profiler)),
            "p",
            projectRoot
        ) as PresetPrefillResult.Failed
        assertTrue(failed.message.contains("invalid program"))

        val argsRun = RunPreset(id = "r", program = "bin/app", args = listOf("", " --flag "))
        val ok = PresetPrefill.resolve(
            catalog(listOf(argsRun), listOf(profiler)),
            "p",
            projectRoot
        ) as PresetPrefillResult.Ok
        assertEquals(listOf("", " --flag "), ok.args)
    }

    @Test
    fun `parser rejects duplicate profiler ids before resolution`() {
        val result = PresetCatalogParser().parse(
            """
            {
              "runs": [{ "id": "r", "program": "bin/app" }],
              "profilers": [
                { "id": "dup", "tool": "ncu", "target": "r", "ncuSet": "basic" },
                { "id": "dup", "tool": "nsys", "target": "r", "nsysTrace": "cuda" }
              ]
            }
            """.trimIndent()
        )

        val failed = result as PresetParseResult.Failed
        val issue = failed.issues.single()
        assertEquals("presets.json:profilers[1].id", issue.path)
        assertEquals("duplicate preset id 'dup'", issue.message)
    }

    @Test
    fun `resolver uses first profiler when a catalog contains duplicate ids`() {
        val first = ProfilerPreset(
            id = "dup",
            target = "r",
            tool = ProfilerTool.NCU,
            options = mapOf("ncuSet" to "basic")
        )
        val second = ProfilerPreset(
            id = "dup",
            target = "r",
            tool = ProfilerTool.NSYS,
            options = mapOf("nsysTrace" to "cuda")
        )
        val run = RunPreset(id = "r", program = "bin/app")

        val ok = PresetPrefill.resolve(
            catalog(listOf(run), listOf(first, second)),
            "dup",
            projectRoot
        ) as PresetPrefillResult.Ok

        assertEquals(first, ok.profiler)
        assertEquals("ncu", ok.toolName)
        assertEquals(mapOf("ncuSet" to "basic"), ok.options)
    }

    @Test
    fun `passes through empty profiler options without adding defaults`() {
        val profiler = ProfilerPreset(id = "p", target = "r", tool = ProfilerTool.NCU)
        val run = RunPreset(id = "r", program = "bin/app")

        val ok = PresetPrefill.resolve(
            catalog(listOf(run), listOf(profiler)),
            "p",
            projectRoot
        ) as PresetPrefillResult.Ok

        assertEquals(emptyMap<String, String>(), ok.options)
    }

    @Test
    fun `reports missing relative program as nonexistent`() {
        val profiler = ProfilerPreset(id = "p", target = "r", tool = ProfilerTool.NCU)
        val run = RunPreset(id = "r", program = "missing/bin/runner")

        val ok = PresetPrefill.resolve(
            catalog(listOf(run), listOf(profiler)),
            "p",
            projectRoot
        ) as PresetPrefillResult.Ok

        assertEquals(projectRoot.resolve("missing/bin/runner").normalize(), ok.program)
        assertFalse(ok.programExists)
    }

    @Test
    fun `reports missing absolute program as absolute with false existence`() {
        val missing = projectRoot.resolve("absent/runner").toAbsolutePath().normalize()
        val profiler = ProfilerPreset(id = "p", target = "r", tool = ProfilerTool.NCU)
        val run = RunPreset(id = "r", program = missing.toString())

        val ok = PresetPrefill.resolve(
            catalog(listOf(run), listOf(profiler)),
            "p",
            projectRoot
        ) as PresetPrefillResult.Ok

        assertEquals(missing, ok.program)
        assertTrue(ok.program.isAbsolute)
        assertFalse(ok.programExists)
    }
}
