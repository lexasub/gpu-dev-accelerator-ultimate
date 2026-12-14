/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.validate

import com.gpudev.projectplugin.model.Severity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * Fixture-driven tests for [PluginValidator]. Every case is a real directory under `@TempDir`, so the
 * validator sees exactly what a user could put in a plugin folder, and every failure is an issue
 * rather than an exception.
 */
class PluginValidatorTest {

    private val validator = PluginValidator()

    @Test
    fun `a clean plugin validates without issues`(@TempDir dir: Path) {
        writePlugin(dir)
        val report = validator.validate(dir)
        assertTrue(report.issues.isEmpty(), render(report))
        assertTrue(report.isValid)
        assertFalse(report.hasErrors)
        assertEquals(emptyList<String>(), report.errors.map { it.toString() })
        assertEquals(emptyList<String>(), report.warnings.map { it.toString() })
    }

    @Test
    fun `a directory without plugin json is an error and never a throw`(@TempDir dir: Path) {
        val report = validator.validate(dir)
        assertTrue(report.hasErrors)
        assertError(report, "plugin.json")
    }

    @Test
    fun `an invalid id is reported at plugin json id`(@TempDir dir: Path) {
        writePlugin(dir, INVALID_ID_MANIFEST)
        val report = validator.validate(dir)
        assertError(report, "plugin.json:id")
        assertFalse(report.isValid)
    }

    @Test
    fun `an unsupported api version is reported at plugin json apiVersion`(@TempDir dir: Path) {
        writePlugin(dir, VALID_MANIFEST.replace("\"apiVersion\": 1", "\"apiVersion\": 2"))
        val report = validator.validate(dir)
        assertError(report, "plugin.json:apiVersion", "apiVersion 2")
    }

    @Test
    fun `a capability listed in provides without a payload is reported`(@TempDir dir: Path) {
        writePlugin(dir, PROVIDES_WITHOUT_PAYLOAD_MANIFEST)
        val report = validator.validate(dir)
        assertError(report, "plugin.json:kernels", "provides")
    }

    @Test
    fun `a payload key that is not listed in provides is reported`(@TempDir dir: Path) {
        writePlugin(dir, PAYLOAD_WITHOUT_PROVIDES_MANIFEST)
        val report = validator.validate(dir)
        assertError(report, "plugin.json:kernels", "provides")
    }

    @Test
    fun `a duplicate capability is an error`(@TempDir dir: Path) {
        writePlugin(dir, DUPLICATE_CAPABILITY_MANIFEST)
        val report = validator.validate(dir)
        assertError(report, "plugin.json:provides", "duplicate capability 'kernels'")
    }

    @Test
    fun `an unknown capability is an error`(@TempDir dir: Path) {
        writePlugin(dir, UNKNOWN_CAPABILITY_MANIFEST)
        val report = validator.validate(dir)
        assertError(report, "plugin.json:provides", "unknown capability 'telemetry'")
    }

    @Test
    fun `a payload path escaping the plugin directory is an error`(@TempDir dir: Path) {
        writePlugin(dir, VALID_MANIFEST.replace("data/kernels.json", "../outside.json"))
        val report = validator.validate(dir)
        assertError(report, "../outside.json", "escapes the plugin directory")
    }

    @Test
    fun `an absolute payload path is an error`(@TempDir dir: Path) {
        writePlugin(dir, VALID_MANIFEST.replace("data/kernels.json", "/etc/passwd"))
        val report = validator.validate(dir)
        assertError(report, "/etc/passwd", "path must be relative")
    }

    @Test
    fun `a missing capability file is reported at its own path`(@TempDir dir: Path) {
        writePlugin(dir, VALID_MANIFEST.replace("data/kernels.json", "data/missing.json"))
        val report = validator.validate(dir)
        assertError(report, "data/missing.json", "file not found")
    }

    @Test
    fun `a kernel regex that does not compile names the field and the pattern`(@TempDir dir: Path) {
        writePlugin(dir)
        write(dir, "data/kernels.json", KERNELS_WITH_BAD_REGEX)
        val report = validator.validate(dir)
        assertError(report, "data/kernels.json:patterns[0].regex", "invalid regex", "[")
    }

    @Test
    fun `a budget regex that does not compile is an error`(@TempDir dir: Path) {
        writePlugin(dir)
        write(dir, "data/transport.json", TRANSPORT_WITH_BAD_REGEX)
        val report = validator.validate(dir)
        assertError(report, "data/transport.json:budget.admitted", "invalid regex")
    }

    @Test
    fun `a timeout outside the allowed range is an error`(@TempDir dir: Path) {
        writePlugin(dir, VALID_MANIFEST.replace("\"timeoutMs\": 5000", "\"timeoutMs\": 100"))
        val report = validator.validate(dir)
        assertError(report, "commands:dump", "timeoutMs 100")
    }

    @Test
    fun `an unknown placeholder is an error`(@TempDir dir: Path) {
        writePlugin(dir, VALID_MANIFEST.replace("{out}", "{bogus}"))
        val report = validator.validate(dir)
        assertError(report, "commands:dump", "unknown placeholder '{bogus}'")
    }

    @Test
    fun `an empty argv is an error`(@TempDir dir: Path) {
        writePlugin(dir, EMPTY_ARGV_MANIFEST)
        val report = validator.validate(dir)
        assertError(report, "commands:dump", "argv")
    }

    @Test
    fun `an absolute workdir is an error`(@TempDir dir: Path) {
        writePlugin(dir, VALID_MANIFEST.replace("\"workdir\": \".\"", "\"workdir\": \"/tmp\""))
        val report = validator.validate(dir)
        assertError(report, "commands:dump", "workdir must be a relative path")
    }

    @Test
    fun `a workdir pointing to a regular file is an error`(@TempDir dir: Path) {
        writePlugin(dir, VALID_MANIFEST.replace("\"workdir\": \".\"", "\"workdir\": \"not-a-dir\""))
        write(dir, "not-a-dir", "content")
        val report = validator.validate(dir)
        assertError(report, "commands:dump", "existing directory inside the plugin directory")
    }

    @Test
    fun `a workdir symlink escaping the plugin root is an error`(@TempDir dir: Path, @TempDir outside: Path) {
        writePlugin(dir)
        Files.createSymbolicLink(dir.resolve("escape"), outside)
        writePlugin(dir, VALID_MANIFEST.replace("\"workdir\": \".\"", "\"workdir\": \"escape\""))
        val report = validator.validate(dir)
        assertError(report, "commands:dump", "existing directory inside the plugin directory")
    }

    @Test
    fun `a blank output is an error`(@TempDir dir: Path) {
        writePlugin(dir, VALID_MANIFEST.replace("[\"dump.json\"]", "[\"   \"]"))
        val report = validator.validate(dir)
        assertError(report, "commands:dump", "output name must not be blank")
    }

    @Test
    fun `an output containing a path separator is an error`(@TempDir dir: Path) {
        writePlugin(dir, VALID_MANIFEST.replace("[\"dump.json\"]", "[\"sub/dump.json\"]"))
        val report = validator.validate(dir)
        assertError(report, "commands:dump", "without path separators")
    }

    @Test
    fun `duplicate outputs in one command are an error`(@TempDir dir: Path) {
        writePlugin(dir, VALID_MANIFEST.replace("[\"dump.json\"]", "[\"dump.json\", \"dump.json\"]"))
        val report = validator.validate(dir)
        assertError(report, "commands:dump", "duplicate output 'dump.json'")
    }

    @Test
    fun `a blank command name is reported at plugin json commands`(@TempDir dir: Path) {
        writePlugin(dir, VALID_MANIFEST.replace("\"dump\": {", "\"   \": {"))
        val report = validator.validate(dir)
        assertError(report, "plugin.json:commands", "must not be blank")
    }

    @Test
    fun `an uppercase command name is reported at plugin json commands`(@TempDir dir: Path) {
        writePlugin(dir, VALID_MANIFEST.replace("\"dump\": {", "\"Dump\": {"))
        val report = validator.validate(dir)
        assertError(report, "plugin.json:commands", "Dump", "must match")
    }

    @Test
    fun `a too long command name is reported at plugin json commands`(@TempDir dir: Path) {
        val longName = "a".repeat(65)
        writePlugin(dir, VALID_MANIFEST.replace("\"dump\": {", "\"$longName\": {"))
        val report = validator.validate(dir)
        assertError(report, "plugin.json:commands", "must match")
    }

    @Test
    fun `a valid command name is accepted`(@TempDir dir: Path) {
        writePlugin(dir, VALID_MANIFEST.replace("\"dump\": {", "\"dump-2\": {"))
        val report = validator.validate(dir)
        assertTrue(report.issues.isEmpty(), render(report))
    }

    @Test
    fun `kernels payload schema rejects blank strings and a blank pattern source`(@TempDir dir: Path) {
        writePlugin(dir)
        write(dir, "data/kernels.json", KERNELS_WITH_INVALID_ENTRIES)
        val report = validator.validate(dir)
        assertError(report, "data/kernels.json:sources[1]", "non-blank")
        assertError(report, "data/kernels.json:patterns[0].source", "non-blank")
    }

    @Test
    fun `presets payload schema rejects duplicate ids a blank program and an unknown tool`(@TempDir dir: Path) {
        writePlugin(dir)
        write(dir, "data/presets.json", PRESETS_WITH_INVALID_ENTRIES)
        val report = validator.validate(dir)
        assertError(report, "data/presets.json:runs[1].id", "duplicate preset id 'once'")
        assertError(report, "data/presets.json:runs[1].program", "non-blank")
        assertError(report, "data/presets.json:profilers[0].tool", "ncu", "nsys")
    }

    @Test
    fun `presets payload schema rejects a profiler target that is not a declared run`(@TempDir dir: Path) {
        writePlugin(dir)
        write(dir, "data/presets.json", PRESETS_WITH_UNKNOWN_TARGET)
        val report = validator.validate(dir)
        assertError(report, "data/presets.json:profilers[0].target", "unknown run id", "missing")
    }

    @Test
    fun `presets payload schema rejects a non-array args field and non-string args`(@TempDir dir: Path) {
        writePlugin(dir)
        write(dir, "data/presets.json", PRESETS_WITH_BAD_ARGS)
        val report = validator.validate(dir)
        assertError(report, "data/presets.json:runs[0].args", "array of strings")
        assertError(report, "data/presets.json:runs[1].args[0]", "non-blank string")
    }

    @Test
    fun `presets payload schema rejects a blank ncuSet`(@TempDir dir: Path) {
        writePlugin(dir)
        write(dir, "data/presets.json", PRESETS_WITH_BLANK_NCU_SET)
        val report = validator.validate(dir)
        assertError(report, "data/presets.json:profilers[0].ncuSet", "non-blank string")
    }

    @Test
    fun `presets payload schema accepts all valid optional fields`(@TempDir dir: Path) {
        writePlugin(dir)
        write(dir, "data/presets.json", VALID_PRESETS_WITH_OPTIONS)
        val report = validator.validate(dir)
        assertTrue(report.issues.isEmpty(), render(report))
    }

    @Test
    fun `transport payload schema rejects a blank host a non-string budget value and a bad cidr`(
        @TempDir dir: Path
    ) {
        writePlugin(dir)
        write(dir, "data/transport.json", TRANSPORT_WITH_INVALID_ENTRIES)
        val report = validator.validate(dir)
        assertError(report, "data/transport.json:roles[0].host", "non-blank")
        assertError(report, "data/transport.json:budget.admitted", "non-blank")
        assertError(report, "data/transport.json:dataPathCidr", "non-blank")
    }

    @Test
    fun `an unknown payload key is only a warning`(@TempDir dir: Path) {
        writePlugin(dir)
        write(dir, "data/kernels.json", KERNELS_WITH_EXTRA_KEY)
        val report = validator.validate(dir)
        assertTrue(report.isValid, render(report))
        assertTrue(
            report.warnings.any { it.path == "data/kernels.json:unexpected" && it.severity == Severity.WARNING },
            render(report)
        )
    }

    @Test
    fun `a payload that is not a JSON object is an error`(@TempDir dir: Path) {
        writePlugin(dir)
        write(dir, "data/kernels.json", "[]")
        val report = validator.validate(dir)
        assertError(report, "data/kernels.json", "JSON object")
    }

    @Test
    fun `a payload that is not valid JSON is an error`(@TempDir dir: Path) {
        writePlugin(dir)
        write(dir, "data/kernels.json", "{ not json")
        val report = validator.validate(dir)
        assertError(report, "data/kernels.json", "invalid JSON")
    }

    private fun assertError(report: ValidationReport, path: String, vararg fragments: String) {
        val matches = report.issues.filter { it.severity == Severity.ERROR && it.path == path }
        assertTrue(matches.isNotEmpty(), "no error at '$path'; issues: ${render(report)}")
        for (fragment in fragments) {
            assertTrue(
                matches.any { it.message.contains(fragment) },
                "no error at '$path' containing '$fragment'; got: ${matches.map { it.message }}"
            )
        }
    }

    private fun render(report: ValidationReport): String =
        report.issues.joinToString(separator = "; ") { it.toString() }

    private fun writePlugin(dir: Path, manifest: String = VALID_MANIFEST) {
        write(dir, "plugin.json", manifest)
        write(dir, "data/kernels.json", VALID_KERNELS)
        write(dir, "data/presets.json", VALID_PRESETS)
        write(dir, "data/transport.json", VALID_TRANSPORT)
    }

    private fun write(dir: Path, relative: String, text: String) {
        val target = dir.resolve(relative)
        Files.createDirectories(target.parent)
        Files.writeString(target, text)
    }

    private companion object {
        const val VALID_MANIFEST = """
            {
              "id": "sample",
              "name": "Sample plugin",
              "apiVersion": 1,
              "provides": ["kernels", "presets", "transport"],
              "commands": {
                "dump": {
                  "argv": ["python3", "{plugin}/scripts/dump.py", "{out}"],
                  "workdir": ".",
                  "timeoutMs": 5000,
                  "outputs": ["dump.json"]
                }
              },
              "kernels": "data/kernels.json",
              "presets": "data/presets.json",
              "transport": "data/transport.json"
            }
        """

        const val INVALID_ID_MANIFEST = """
            {
              "id": "Bad_Id",
              "name": "Sample plugin",
              "apiVersion": 1,
              "provides": ["kernels"],
              "kernels": "data/kernels.json"
            }
        """

        const val PROVIDES_WITHOUT_PAYLOAD_MANIFEST = """
            {
              "id": "sample",
              "name": "Sample plugin",
              "apiVersion": 1,
              "provides": ["kernels"]
            }
        """

        const val PAYLOAD_WITHOUT_PROVIDES_MANIFEST = """
            {
              "id": "sample",
              "name": "Sample plugin",
              "apiVersion": 1,
              "provides": ["presets"],
              "kernels": "data/kernels.json",
              "presets": "data/presets.json"
            }
        """

        const val UNKNOWN_CAPABILITY_MANIFEST = """
            {
              "id": "sample",
              "name": "Sample plugin",
              "apiVersion": 1,
              "provides": ["kernels", "telemetry"],
              "kernels": "data/kernels.json"
            }
        """

        const val DUPLICATE_CAPABILITY_MANIFEST = """
            {
              "id": "sample",
              "name": "Sample plugin",
              "apiVersion": 1,
              "provides": ["kernels", "kernels"],
              "kernels": "data/kernels.json"
            }
        """

        const val EMPTY_ARGV_MANIFEST = """
            {
              "id": "sample",
              "name": "Sample plugin",
              "apiVersion": 1,
              "provides": ["kernels"],
              "commands": {
                "dump": {
                  "argv": [],
                  "workdir": ".",
                  "timeoutMs": 5000
                }
              },
              "kernels": "data/kernels.json"
            }
        """

        const val VALID_KERNELS = """
            {
              "sources": ["kernels/**/*.cu"],
              "artifacts": ["build/bin/runner"],
              "patterns": [{"regex": "gemm_.*_kernel", "source": "kernels/common"}]
            }
        """

        const val KERNELS_WITH_BAD_REGEX = """
            {
              "sources": ["kernels/**/*.cu"],
              "artifacts": ["build/bin/runner"],
              "patterns": [{"regex": "[", "source": "kernels/common"}]
            }
        """

        const val KERNELS_WITH_INVALID_ENTRIES = """
            {
              "sources": ["kernels/**/*.cu", "   "],
              "artifacts": ["build/bin/runner"],
              "patterns": [{"regex": "gemm", "source": " "}]
            }
        """

        const val KERNELS_WITH_EXTRA_KEY = """
            {
              "sources": ["kernels/**/*.cu"],
              "artifacts": ["build/bin/runner"],
              "patterns": [{"regex": "gemm", "source": "kernels"}],
              "unexpected": true
            }
        """

        const val VALID_PRESETS = """
            {
              "runs": [{"id": "once", "program": "build/bin/runner", "args": ["--once"]}],
              "profilers": [{"id": "ncu-once", "tool": "ncu", "target": "once"}]
            }
        """

        const val PRESETS_WITH_INVALID_ENTRIES = """
            {
              "runs": [
                {"id": "once", "program": "build/bin/runner"},
                {"id": "once", "program": "   "}
              ],
              "profilers": [{"id": "vtune-once", "tool": "vtune", "target": "once"}]
            }
        """

        const val PRESETS_WITH_UNKNOWN_TARGET = """
            {
              "runs": [{"id": "once", "program": "build/bin/runner"}],
              "profilers": [{"id": "ncu-missing", "tool": "ncu", "target": "missing"}]
            }
        """

        const val PRESETS_WITH_BAD_ARGS = """
            {
              "runs": [
                {"id": "once", "program": "build/bin/runner", "args": "--once"},
                {"id": "twice", "program": "build/bin/runner", "args": [42]}
              ],
              "profilers": [{"id": "ncu-once", "tool": "ncu", "target": "once"}]
            }
        """

        const val PRESETS_WITH_BLANK_NCU_SET = """
            {
              "runs": [{"id": "once", "program": "build/bin/runner"}],
              "profilers": [
                {"id": "ncu-once", "tool": "ncu", "target": "once", "ncuSet": "   "}
              ]
            }
        """

        const val VALID_PRESETS_WITH_OPTIONS = """
            {
              "runs": [{
                "id": "once",
                "program": "build/bin/runner",
                "args": ["--once", "--seed=7"],
                "cwd": "build"
              }],
              "profilers": [{
                "id": "ncu-once",
                "tool": "ncu",
                "target": "once",
                "ncuSet": "basic",
                "nsysTrace": "cuda"
              }]
            }
        """

        const val VALID_TRANSPORT = """
            {
              "roles": [{"id": "prefill", "host": "prefill.example"}],
              "budget": {"admitted": "admitted: request=(?<request>\\d+)"},
              "dataPathCidr": "198.51.100.0/24"
            }
        """

        const val TRANSPORT_WITH_BAD_REGEX = """
            {
              "roles": [{"id": "prefill", "host": "prefill.example"}],
              "budget": {"admitted": "("},
              "dataPathCidr": "198.51.100.0/24"
            }
        """

        const val TRANSPORT_WITH_INVALID_ENTRIES = """
            {
              "roles": [{"id": "prefill", "host": " "}],
              "budget": {"admitted": 42},
              "dataPathCidr": 7
            }
        """
    }
}
