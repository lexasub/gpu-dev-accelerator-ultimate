/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.manifest

import com.gpudev.projectplugin.model.ValidationIssue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ManifestParserTest {

    @TempDir
    lateinit var tempDir: Path

    private val parser = ManifestParser()

    @Test
    fun `parses a full manifest`() {
        val manifest = manifestOf(
            parser.parse(
                """
                {
                  "id": "gpu-demo",
                  "name": "GPU demo plugin",
                  "apiVersion": 1,
                  "requiresGpuDev": "1.2.0",
                  "provides": ["kernels", "presets", "transport"],
                  "commands": {
                    "inspect": {
                      "argv": ["python3", "scripts/inspect.py", "{project}"],
                      "workdir": "scripts",
                      "timeoutMs": 60000,
                      "outputs": ["report.json"]
                    }
                  },
                  "kernels": "data/kernels.json",
                  "presets": "data/presets.json",
                  "transport": "data/transport.json"
                }
                """.trimIndent()
            )
        )

        assertEquals("gpu-demo", manifest.id)
        assertEquals("GPU demo plugin", manifest.name)
        assertEquals(1, manifest.apiVersion)
        assertEquals("1.2.0", manifest.requiresGpuDev)
        assertEquals(listOf("kernels", "presets", "transport"), manifest.provides)
        assertEquals("data/kernels.json", manifest.kernels)
        assertEquals("data/presets.json", manifest.presets)
        assertEquals("data/transport.json", manifest.transport)

        val command = manifest.commands.getValue("inspect")
        assertEquals(listOf("python3", "scripts/inspect.py", "{project}"), command.argv)
        assertEquals("scripts", command.workdir)
        assertEquals(60_000L, command.timeoutMs)
        assertEquals(listOf("report.json"), command.outputs)
    }

    @Test
    fun `parses a minimal manifest with empty optional fields`() {
        val manifest = manifestOf(
            parser.parse(
                """
                {
                  "id": "tiny",
                  "name": "Tiny plugin",
                  "apiVersion": 1,
                  "provides": [],
                  "commands": {"hello": {"argv": ["echo"], "timeoutMs": 1000}}
                }
                """.trimIndent()
            )
        )

        assertNull(manifest.requiresGpuDev)
        assertNull(manifest.kernels)
        assertNull(manifest.presets)
        assertNull(manifest.transport)
        assertEquals(setOf("hello"), manifest.commands.keys)
        assertEquals(emptyList<String>(), manifest.provides)
    }

    @Test
    fun `applies command defaults for workdir and outputs`() {
        val manifest = manifestOf(
            parser.parse(
                """
                {
                  "id": "cmd-plugin",
                  "name": "Command plugin",
                  "apiVersion": 1,
                  "provides": [],
                  "commands": {
                    "build": {"argv": ["make"], "timeoutMs": 30000},
                    "test": {
                      "argv": ["make", "test"],
                      "timeoutMs": 1500,
                      "workdir": "scripts",
                      "outputs": ["out.json"]
                    }
                  }
                }
                """.trimIndent()
            )
        )

        val build = manifest.commands.getValue("build")
        assertEquals(".", build.workdir)
        assertTrue(build.outputs.isEmpty())
        assertEquals(30_000L, build.timeoutMs)

        val test = manifest.commands.getValue("test")
        assertEquals("scripts", test.workdir)
        assertEquals(listOf("out.json"), test.outputs)
        assertEquals(1_500L, test.timeoutMs)
    }

    @Test
    fun `rejects an apiVersion other than the supported one`() {
        for (version in listOf("0", "2", "2147483648")) {
            val issues = issuesOf(
                parser.parse(
                    """
                    {"id": "gpu-demo", "name": "Demo", "apiVersion": $version, "provides": [], "commands": {"run":{"argv":["x"],"timeoutMs":1000}}}
                    """.trimIndent()
                )
            )
            assertTrue(
                issues.any { it.path == "plugin.json:apiVersion" },
                "apiVersion=$version produced no issue: $issues"
            )
        }
    }

    @Test
    fun `rejects duplicate and unknown capabilities`() {
        val duplicates = issuesOf(
            parser.parse(
                """{"id": "gpu-demo", "name": "Demo", "apiVersion": 1, "provides": ["commands", "commands"]}"""
            )
        )
        assertHasIssue(duplicates, "plugin.json:provides", "duplicate capability 'commands'")

        val unknown = issuesOf(
            parser.parse(
                """{"id": "gpu-demo", "name": "Demo", "apiVersion": 1, "provides": ["gadgets"]}"""
            )
        )
        assertHasIssue(unknown, "plugin.json:provides", "unknown capability 'gadgets'")
    }

    @Test
    fun `rejects command keys and limits outside the contract`() {
        val issues = issuesOf(
            parser.parse(
                """
                {
                  "id": "gpu-demo",
                  "name": "Demo",
                  "apiVersion": 1,
                  "provides": [],
                  "commands": {
                    "run": {
                      "argv": ["true"],
                      "timeoutMs": 999999999,
                      "workdir": "/tmp",
                      "env": {"A": "1"}
                    }
                  }
                }
                """.trimIndent()
            )
        )

        assertHasIssue(issues, "commands:run", "unknown key 'env'")
        assertHasIssue(issues, "commands:run", "workdir must be a relative path inside the plugin directory")
        assertHasIssue(
            issues,
            "commands:run",
            "timeoutMs 999999999 is outside ${PluginCommand.MIN_TIMEOUT_MS}..${PluginCommand.MAX_TIMEOUT_MS}"
        )
    }

    @Test
    fun `rejects workdir with parent traversal components`() {
        val workdirs = listOf("../x", "a/../b", "a\\..\\b", "..", "a/b/../../c")
        for (workdir in workdirs) {
            val escaped = workdir.replace("\\", "\\\\")
            val issues = issuesOf(
                parser.parse(
                    """{"id": "gpu-demo", "name": "Demo", "apiVersion": 1, "provides": [], """ +
                        """"commands": {"run": {"argv": ["true"], "timeoutMs": 1000, "workdir": "$escaped"}}}"""
                )
            )
            assertHasIssue(
                issues,
                "commands:run",
                "workdir must be a relative path inside the plugin directory"
            )
        }
    }

    @Test
    fun `rejects a blank workdir`() {
        val issues = issuesOf(
            parser.parse(
                """{"id": "gpu-demo", "name": "Demo", "apiVersion": 1, "provides": [], """ +
                    """"commands": {"run": {"argv": ["true"], "timeoutMs": 1000, "workdir": "   "}}}"""
            )
        )

        assertHasIssue(issues, "commands:run", "workdir must not be blank")
    }

    @Test
    fun `accepts dot and nested relative workdirs`() {
        val workdirs = listOf(".", "scripts", "a/b/c")
        for (workdir in workdirs) {
            val manifest = manifestOf(
                parser.parse(
                    """{"id": "gpu-demo", "name": "Demo", "apiVersion": 1, "provides": [], """ +
                        """"commands": {"run": {"argv": ["true"], "timeoutMs": 1000, "workdir": "$workdir"}}}"""
                )
            )
            assertEquals(workdir, manifest.commands.getValue("run").workdir)
        }
    }

    @Test
    fun `rejects an unknown top-level key`() {
        val issues = issuesOf(
            parser.parse(
                """
                {
                  "id": "gpu-demo",
                  "name": "Demo",
                  "apiVersion": 1,
                  "provides": [],
                  "foo": true
                }
                """.trimIndent()
            )
        )

        assertHasIssue(issues, "plugin.json", "unknown key 'foo'")
    }

    @Test
    fun `rejects a non-integer apiVersion`() {
        val issues = issuesOf(
            parser.parse(
                """
                {"id": "gpu-demo", "name": "Demo", "apiVersion": "one", "provides": [], "commands": {"run":{"argv":["x"],"timeoutMs":1000}}}
                """.trimIndent()
            )
        )

        assertHasIssue(issues, "plugin.json:apiVersion", "apiVersion must be an integer")
    }

    @Test
    fun `rejects provides that is not an array`() {
        val issues = issuesOf(
            parser.parse(
                """
                {"id": "gpu-demo", "name": "Demo", "apiVersion": 1, "provides": "kernels"}
                """.trimIndent()
            )
        )

        assertHasIssue(issues, "plugin.json:provides", "provides must be an array of strings")
    }

    @Test
    fun `rejects a capability without its payload`() {
        val issues = issuesOf(
            parser.parse(
                """
                {"id": "gpu-demo", "name": "Demo", "apiVersion": 1, "provides": ["kernels"]}
                """.trimIndent()
            )
        )

        assertHasIssue(
            issues,
            "plugin.json:kernels",
            "'kernels' is listed in provides but its payload is missing"
        )
    }

    @Test
    fun `rejects a payload that is not listed in provides`() {
        val issues = issuesOf(
            parser.parse(
                """
                {
                  "id": "gpu-demo",
                  "name": "Demo",
                  "apiVersion": 1,
                  "provides": ["presets"],
                  "kernels": "data/kernels.json",
                  "presets": "data/presets.json"
                }
                """.trimIndent()
            )
        )

        assertEquals(1, issues.size, "expected only the stale payload to be reported, got: $issues")
        assertHasIssue(issues, "plugin.json:kernels", "payload 'kernels' is present but not listed in provides")
    }

    @Test
    fun `rejects a missing id`() {
        val issues = issuesOf(
            parser.parse("""{"name": "Demo", "apiVersion": 1, "provides": [], "commands": {"run":{"argv":["x"],"timeoutMs":1000}}}""")
        )

        assertHasIssue(issues, "plugin.json:id", "id is required")
    }

    @Test
    fun `rejects a blank name`() {
        val issues = issuesOf(
            parser.parse(
                """{"id": "gpu-demo", "name": "   ", "apiVersion": 1, "provides": [], """ +
                    """"commands": {"run":{"argv":["x"],"timeoutMs":1000}}}"""
            )
        )

        assertHasIssue(issues, "plugin.json:name", "name must not be blank")
    }

    @Test
    fun `accepts a name of exactly 80 characters`() {
        val name = "a".repeat(80)
        val manifest = manifestOf(
            parser.parse(
                """{"id": "gpu-demo", "name": "$name", "apiVersion": 1, "provides": [], """ +
                    """"commands": {"run":{"argv":["x"],"timeoutMs":1000}}}"""
            )
        )

        assertEquals(name, manifest.name)
    }

    @Test
    fun `rejects a name longer than 80 characters`() {
        val name = "a".repeat(81)
        val issues = issuesOf(
            parser.parse(
                """{"id": "gpu-demo", "name": "$name", "apiVersion": 1, "provides": [], """ +
                    """"commands": {"run":{"argv":["x"],"timeoutMs":1000}}}"""
            )
        )

        assertHasIssue(issues, "plugin.json:name", "name must be 1..80 characters")
    }

    @Test
    fun `rejects an id that breaks the pattern`() {
        val issues = issuesOf(
            parser.parse(
                """{"id": "My_Id", "name": "Demo", "apiVersion": 1, "provides": [], """ +
                    """"commands": {"run":{"argv":["x"],"timeoutMs":1000}}}"""
            )
        )

        assertHasIssue(issues, "plugin.json:id", "id must match [a-z0-9][a-z0-9-]{1,31}")
    }

    @Test
    fun `rejects a malformed command`() {
        val issues = issuesOf(
            parser.parse(
                """
                {
                  "id": "gpu-demo",
                  "name": "Demo",
                  "apiVersion": 1,
                  "provides": [],
                  "commands": {"run": {"argv": [], "timeoutMs": "soon"}}
                }
                """.trimIndent()
            )
        )

        assertHasIssue(issues, "commands:run", "argv must be a non-empty array of strings")
        assertHasIssue(issues, "commands:run", "timeoutMs must be a number")
    }

    @Test
    fun `rejects invalid JSON`() {
        val issues = issuesOf(parser.parse("""{"id": "gpu-demo", "name": """))

        assertEquals("plugin.json", issues.single().path)
        assertEquals("not valid JSON", issues.single().message)
    }

    @Test
    fun `rejects deeply nested JSON without throwing`() {
        val nested = "[".repeat(50_000) + "]".repeat(50_000)

        val issues = issuesOf(parser.parse(nested))

        assertEquals("plugin.json", issues.single().path)
        assertEquals("not valid JSON", issues.single().message)
    }

    @Test
    fun `rejects an empty document`() {
        val issues = issuesOf(parser.parse("   \n\t "))

        assertEquals("plugin.json", issues.single().path)
        assertEquals("the manifest is empty", issues.single().message)
    }

    @Test
    fun `rejects JSON that is not an object`() {
        val issues = issuesOf(parser.parse("[]"))

        assertEquals("the manifest must be a JSON object", issues.single().message)
    }

    @Test
    fun `reports a missing manifest file as a failure`() {
        val issues = issuesOf(parser.parseFile(tempDir.resolve("plugin.json")))

        assertEquals("plugin.json", issues.single().path)
        assertTrue(
            issues.single().message.startsWith("cannot read "),
            "expected a readable message, got: ${issues.single().message}"
        )
    }

    @Test
    fun `parses a manifest file from disk`() {
        val path = tempDir.resolve("plugin.json")
        Files.writeString(
            path,
            """
            {
              "id": "gpu-demo",
              "name": "Demo",
              "apiVersion": 1,
              "provides": [],
              "commands": {"run": {"argv": ["true"], "timeoutMs": 1000}}
            }
            """.trimIndent()
        )

        val manifest = manifestOf(parser.parseFile(path))

        assertEquals("gpu-demo", manifest.id)
    }


    @Test
    fun `rejects an oversized manifest file`() {
        val path = tempDir.resolve("plugin.json")
        Files.writeString(path, "a".repeat(2 * 1024 * 1024 + 1))

        val issues = issuesOf(parser.parseFile(path))

        assertEquals("plugin.json", issues.single().path)
        assertTrue(
            issues.single().message.contains("file is too large"),
            "expected an oversized-file message, got: ${issues.single().message}"
        )
    }

    private fun manifestOf(result: ManifestParseResult): PluginManifest = when (result) {
        is ManifestParseResult.Ok -> result.manifest
        is ManifestParseResult.Failed -> throw AssertionError("expected a manifest, got: ${result.issues}")
    }

    private fun issuesOf(result: ManifestParseResult): List<ValidationIssue> = when (result) {
        is ManifestParseResult.Failed -> result.issues
        is ManifestParseResult.Ok -> throw AssertionError("expected issues, got manifest '${result.manifest.id}'")
    }

    private fun assertHasIssue(issues: List<ValidationIssue>, path: String, message: String) {
        assertTrue(
            issues.any { it.path == path && it.message == message },
            "expected '$path' / '$message', got: $issues"
        )
    }
}
