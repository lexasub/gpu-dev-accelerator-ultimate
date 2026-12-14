/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.presets

import com.gpudev.projectplugin.model.Severity
import com.gpudev.projectplugin.model.ValidationIssue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PresetCatalogTest {

    private val parser = PresetCatalogParser()

    private fun ok(text: String): PresetParseResult.Ok = parser.parse(text) as PresetParseResult.Ok

    private fun failed(text: String): List<ValidationIssue> =
        (parser.parse(text) as PresetParseResult.Failed).issues

    private fun assertIssue(issues: List<ValidationIssue>, path: String, fragment: String) {
        assertTrue(
            issues.any { it.severity == Severity.ERROR && it.path == path && it.message.contains(fragment) },
            "expected error at $path containing '$fragment' in $issues"
        )
    }

    @Test
    fun `parses the shipped template shape with runs and profilers`() {
        val result = ok(
            """
            {
              "runs": [
                {
                  "id": "run-once",
                  "program": "build/bin/example-runner",
                  "args": ["--once", "--max-tokens", "8"]
                }
              ],
              "profilers": [
                {
                  "id": "ncu-run-once",
                  "tool": "ncu",
                  "target": "run-once",
                  "ncuSet": "detailed"
                },
                {
                  "id": "nsys-run-once",
                  "tool": "nsys",
                  "target": "run-once",
                  "nsysTrace": "cuda,osrt"
                }
              ]
            }
            """.trimIndent()
        )

        assertTrue(result.warnings.isEmpty())
        val catalog = result.catalog
        assertEquals(1, catalog.runs.size)
        val run = catalog.runs.single()
        assertEquals("run-once", run.id)
        assertEquals("build/bin/example-runner", run.program)
        assertEquals(listOf("--once", "--max-tokens", "8"), run.args)
        assertNull(run.cwd)

        assertEquals(2, catalog.profilers.size)
        val ncu = catalog.profilers[0]
        assertEquals("ncu-run-once", ncu.id)
        assertEquals("run-once", ncu.target)
        assertEquals(ProfilerTool.NCU, ncu.tool)
        assertEquals(mapOf("ncuSet" to "detailed"), ncu.options)

        val nsys = catalog.profilers[1]
        assertEquals("nsys-run-once", nsys.id)
        assertEquals("run-once", nsys.target)
        assertEquals(ProfilerTool.NSYS, nsys.tool)
        assertEquals(mapOf("nsysTrace" to "cuda,osrt"), nsys.options)
    }

    @Test
    fun `parses optional cwd and defaults omitted args to an empty list`() {
        val result = ok(
            """
            {
              "runs": [
                { "id": "default-run", "program": "bin/app" },
                { "id": "cwd-run", "program": "bin/app", "args": [], "cwd": "build" }
              ],
              "profilers": []
            }
            """.trimIndent()
        )

        assertEquals(emptyList<String>(), result.catalog.runs[0].args)
        assertNull(result.catalog.runs[0].cwd)
        assertEquals(emptyList<String>(), result.catalog.runs[1].args)
        assertEquals("build", result.catalog.runs[1].cwd)
        assertTrue(result.catalog.profilers.isEmpty())
    }

    @Test
    fun `parses a minimal catalog with empty groups`() {
        val result = ok("""{"runs": [], "profilers": []}""")

        assertEquals(emptyList<RunPreset>(), result.catalog.runs)
        assertEquals(emptyList<ProfilerPreset>(), result.catalog.profilers)
        assertTrue(result.warnings.isEmpty())
    }

    @Test
    fun `rejects duplicate ids within a group but allows the same id across groups`() {
        val duplicateRuns = failed(
            """
            {
              "runs": [
                { "id": "dup", "program": "bin/a" },
                { "id": "dup", "program": "bin/b" }
              ],
              "profilers": []
            }
            """.trimIndent()
        )
        assertIssue(duplicateRuns, "presets.json:runs[1].id", "duplicate preset id 'dup'")

        val duplicateProfilers = failed(
            """
            {
              "runs": [],
              "profilers": [
                { "id": "dup", "tool": "ncu", "target": "r" },
                { "id": "dup", "tool": "nsys", "target": "r" }
              ]
            }
            """.trimIndent()
        )
        assertIssue(duplicateProfilers, "presets.json:profilers[1].id", "duplicate preset id 'dup'")

        val shared = ok(
            """
            {
              "runs": [{ "id": "same", "program": "bin/a" }],
              "profilers": [{ "id": "same", "tool": "ncu", "target": "same" }]
            }
            """.trimIndent()
        )
        assertEquals("same", shared.catalog.runs.single().id)
        assertEquals("same", shared.catalog.profilers.single().id)
    }

    @Test
    fun `rejects missing required fields and blank values`() {
        val missing = failed(
            """
            {
              "runs": [{ "id": "r1" }],
              "profilers": [{ "id": "p1" }]
            }
            """.trimIndent()
        )
        assertIssue(missing, "presets.json:runs[0].program", "program is required")
        assertIssue(missing, "presets.json:profilers[0].target", "target is required")
        assertIssue(missing, "presets.json:profilers[0].tool", "tool is required")

        val blank = failed(
            """
            {
              "runs": [{ "id": "  ", "program": "" }],
              "profilers": [{ "id": "p1", "target": " ", "tool": "ncu" }]
            }
            """.trimIndent()
        )
        assertIssue(blank, "presets.json:runs[0].id", "must not be blank")
        assertIssue(blank, "presets.json:runs[0].program", "must not be blank")
        assertIssue(blank, "presets.json:profilers[0].target", "must not be blank")

        val noGroups = failed("{}")
        assertIssue(noGroups, "presets.json:runs", "runs is required")
        assertIssue(noGroups, "presets.json:profilers", "profilers is required")
    }

    @Test
    fun `rejects wrong types for groups elements and fields`() {
        val groupTypes = failed("""{"runs": {}, "profilers": "none"}""")
        assertIssue(groupTypes, "presets.json:runs", "must be an array")
        assertIssue(groupTypes, "presets.json:profilers", "must be an array")

        val elementTypes = failed("""{"runs": ["nope"], "profilers": [42]}""")
        assertIssue(elementTypes, "presets.json:runs[0]", "run must be an object")
        assertIssue(elementTypes, "presets.json:profilers[0]", "profiler must be an object")

        val fieldTypes = failed(
            """
            {
              "runs": [{ "id": 7, "program": true, "args": "--once", "cwd": 3 }],
              "profilers": [{ "id": "p1", "target": 1, "tool": false, "ncuSet": 5 }]
            }
            """.trimIndent()
        )
        assertIssue(fieldTypes, "presets.json:runs[0].id", "id must be a string")
        assertIssue(fieldTypes, "presets.json:runs[0].program", "program must be a string")
        assertIssue(fieldTypes, "presets.json:runs[0].args", "args must be an array of strings")
        assertIssue(fieldTypes, "presets.json:runs[0].cwd", "cwd must be a string")
        assertIssue(fieldTypes, "presets.json:profilers[0].target", "target must be a string")
        assertIssue(fieldTypes, "presets.json:profilers[0].tool", "tool must be a string")
        assertIssue(fieldTypes, "presets.json:profilers[0].ncuSet", "ncuSet must be a string")
    }

    @Test
    fun `rejects non-string args elements`() {
        val issues = failed(
            """
            {
              "runs": [{ "id": "r1", "program": "bin/a", "args": ["ok", 2, null, true] }],
              "profilers": []
            }
            """.trimIndent()
        )
        assertIssue(issues, "presets.json:runs[0].args[1]", "must be a string")
        assertIssue(issues, "presets.json:runs[0].args[2]", "must be a string")
        assertIssue(issues, "presets.json:runs[0].args[3]", "must be a string")
    }

    @Test
    fun `rejects invalid profiler tools and blank options`() {
        val issues = failed(
            """
            {
              "runs": [],
              "profilers": [
                { "id": "p1", "tool": "vtune", "target": "r1" },
                { "id": "p2", "tool": "ncu", "target": "r1", "nsysTrace": " " }
              ]
            }
            """.trimIndent()
        )
        assertIssue(issues, "presets.json:profilers[0].tool", "tool must be 'ncu' or 'nsys'")
        assertIssue(issues, "presets.json:profilers[1].nsysTrace", "must not be blank")
    }

    @Test
    fun `collects unknown top-level keys as warnings and ignores unknown nested keys`() {
        val result = ok(
            """
            {
              "runs": [{ "id": "r1", "program": "bin/a", "note": "ignored" }],
              "profilers": [],
              "futureField": true
            }
            """.trimIndent()
        )
        assertEquals(1, result.warnings.size)
        val warning = result.warnings.single()
        assertEquals(Severity.WARNING, warning.severity)
        assertEquals("presets.json:futureField", warning.path)
        assertEquals("unknown key 'futureField'", warning.message)
        assertEquals("r1", result.catalog.runs.single().id)
    }

    @Test
    fun `rejects malformed JSON and non-object roots without throwing`() {
        for (text in listOf("", "   ", "{\"runs\": [", "not json", "{\"runs\": [],}", "{'runs': []}")) {
            val issues = failed(text)
            assertTrue(issues.isNotEmpty(), "expected failure for '$text'")
            assertEquals("presets.json", issues.single().path)
        }

        for (text in listOf("[]", "\"text\"", "42", "null", "true")) {
            val issues = failed(text)
            assertIssue(issues, "presets.json", "must be a JSON object")
        }
    }
}
