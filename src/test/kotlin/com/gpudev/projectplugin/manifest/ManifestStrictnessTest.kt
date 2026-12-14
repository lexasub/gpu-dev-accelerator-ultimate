/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.manifest

import com.gpudev.projectplugin.model.Severity
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Adversarial spec for [ManifestParser]. Every malformed document must come back as
 * [ManifestParseResult.Failed] carrying at least one [Severity.ERROR], and no input may escape as an
 * exception. All checks run through [parse], which wraps `parse()` in `assertDoesNotThrow`.
 */
class ManifestStrictnessTest {

    private val parser = ManifestParser()

    private val validManifest = """
        {
          "id": "gpu-lab",
          "name": "GPU lab",
          "apiVersion": 1,
          "requiresGpuDev": ">=2026.10",
          "provides": ["kernels"],
          "commands": {
            "run": {
              "argv": ["bin/run", "--once", "{out}"],
              "workdir": ".",
              "timeoutMs": 1800000,
              "outputs": ["plan.json"]
            }
          },
          "kernels": "data/kernels.json"
        }
    """.trimIndent()

    // --- accept path ---

    @Test
    fun `fully valid manifest parses to Ok`() {
        val result = parse(validManifest)
        assertTrue(result is ManifestParseResult.Ok, "expected Ok, got $result")
        val manifest = (result as ManifestParseResult.Ok).manifest

        assertEquals("gpu-lab", manifest.id)
        assertEquals("GPU lab", manifest.name)
        assertEquals(PluginManifest.API_VERSION, manifest.apiVersion)
        assertEquals(">=2026.10", manifest.requiresGpuDev)
        assertEquals(listOf("kernels"), manifest.provides)
        assertEquals("data/kernels.json", manifest.kernels)
        assertTrue(manifest.presets == null, "presets should be absent")
        assertTrue(manifest.transport == null, "transport should be absent")

        assertEquals(setOf("run"), manifest.commands.keys)
        val run = manifest.commands.getValue("run")
        assertEquals(listOf("bin/run", "--once", "{out}"), run.argv)
        assertEquals(".", run.workdir)
        assertEquals(PluginCommand.MAX_TIMEOUT_MS, run.timeoutMs)
        assertEquals(listOf("plan.json"), run.outputs)
    }

    @Test
    fun `minimal manifest fills the documented defaults`() {
        val text = manifest {
            stringField("id", "ab")
            stringField("name", "A")
            field("apiVersion", "1")
            field("provides", "[]")
            field("commands", """{"run": {"argv": ["run"], "timeoutMs": 1000}}""")
        }
        val result = parse(text)
        assertTrue(result is ManifestParseResult.Ok, "expected Ok, got $result")
        val manifest = (result as ManifestParseResult.Ok).manifest

        assertTrue(manifest.requiresGpuDev == null, "requiresGpuDev should default to null")
        assertTrue(manifest.kernels == null, "kernels should default to null")
        assertTrue(manifest.presets == null, "presets should default to null")
        assertTrue(manifest.transport == null, "transport should default to null")

        val run = manifest.commands.getValue("run")
        assertEquals(".", run.workdir)
        assertEquals(emptyList<String>(), run.outputs)
        assertEquals(PluginCommand.MIN_TIMEOUT_MS, run.timeoutMs)
    }

    // --- top level shape ---

    @Test
    fun `non object top level json is rejected`() {
        val inputs = listOf(
            "",
            "   ",
            "\n\t \n",
            "[]",
            """[{"id": "gpu-lab"}]""",
            "\"gpu-lab\"",
            "42",
            "-1",
            "1.5",
            "true",
            "false",
            "null"
        )
        for (text in inputs) {
            rejection(text)
        }
    }

    @Test
    fun `broken json syntax is rejected`() {
        val inputs = listOf(
            "{",
            "not json",
            """{"id": }""",
            """{"id": "gpu-lab", "name": }""",
            """{"id": "gpu-lab", "name": "GPU lab", "apiVersion": 1, "provides": [}"""
        )
        for (text in inputs) {
            rejection(text)
        }
    }

    @Test
    fun `unknown top level keys are rejected`() {
        val one = manifestWithCommands(ManifestSpec(ECHO_COMMAND)) { field("extra", "1") }
        val oneIssues = rejection(one).issues
        assertTrue(
            oneIssues.any { it.path == "plugin.json" && it.message.contains("extra") },
            "no unknown-key issue for 'extra': $oneIssues"
        )

        val several = manifestWithCommands(ManifestSpec(ECHO_COMMAND)) {
            stringField("foo", "bar")
            field("baz", "true")
        }
        val severalIssues = rejection(several).issues
        assertTrue(severalIssues.any { it.message.contains("foo") }, "missing 'foo': $severalIssues")
        assertTrue(severalIssues.any { it.message.contains("baz") }, "missing 'baz': $severalIssues")

        val wrongCase = manifestWithCommands(ManifestSpec(ECHO_COMMAND)) { stringField("Id", "gpu-lab") }
        val caseIssues = rejection(wrongCase).issues
        assertTrue(
            caseIssues.any { it.path == "plugin.json" && it.message.contains("Id") },
            "a key differing only by case must be unknown: $caseIssues"
        )
    }

    // --- apiVersion ---

    @Test
    fun `api version must be an integer`() {
        // 1.0 is deliberately absent: whether an integral double counts as an int is a judgement
        // call the contract leaves to the parser.
        val wrongTypes = listOf("\"1\"", "1.5", "1.25", "true", "null", "[]", "{}")
        for (raw in wrongTypes) {
            val text = manifestWithCommands(ManifestSpec(ECHO_COMMAND, apiVersion = raw))
            val issues = rejection(text).issues
            assertTrue(
                issues.any { it.path == "plugin.json:apiVersion" },
                "apiVersion=$raw produced no plugin.json:apiVersion issue: $issues"
            )
        }
    }

    @Test
    fun `api version outside the supported value is rejected`() {
        // The contract hands the equality check to PluginValidator, but parse() must not return Ok
        // for a version that can never load. This test pins rejection at parse time.
        val unsupported = listOf("-1", "0", "2147483648", "9999999999999", "1e100")
        for (raw in unsupported) {
            val text = manifestWithCommands(ManifestSpec(ECHO_COMMAND, apiVersion = raw))
            val issues = rejection(text).issues
            assertTrue(
                issues.any { it.path == "plugin.json:apiVersion" },
                "apiVersion=$raw produced no plugin.json:apiVersion issue: $issues"
            )
        }
    }

    // --- provides and payloads ---

    @Test
    fun `provides must be an array of strings`() {
        val wrongShapes = listOf(
            "\"commands\"",
            """{"commands": true}""",
            """["commands", 1]""",
            """["commands", null]""",
            """["commands", {"name": "commands"}]""",
            "null"
        )
        for (raw in wrongShapes) {
            val text = manifestWithCommands(ManifestSpec(ECHO_COMMAND, provides = raw))
            val issues = rejection(text).issues
            assertTrue(
                issues.any { it.path.startsWith("plugin.json:provides") },
                "provides=$raw produced no plugin.json:provides issue: $issues"
            )
        }
    }

    @Test
    fun `missing or empty provides is rejected`() {
        val missing = manifest {
            stringField("id", "gpu-lab")
            stringField("name", "GPU lab")
            field("apiVersion", "1")
        }
        val empty = manifest {
            stringField("id", "gpu-lab")
            stringField("name", "GPU lab")
            field("apiVersion", "1")
            field("provides", "[]")
        }
        for (text in listOf(missing, empty)) {
            val issues = rejection(text).issues
            assertTrue(
                issues.any { it.path == "plugin.json:provides" },
                "expected plugin.json:provides issue: $issues"
            )
        }
    }

    @Test
    fun `duplicate capabilities are rejected`() {
        val text = manifestWithCommands(ManifestSpec(ECHO_COMMAND, provides = """["kernels", "kernels"]"""))
        val issues = rejection(text).issues
        assertTrue(
            issues.any { it.path.startsWith("plugin.json:provides") && it.message.contains("duplicate") },
            "expected a duplicate error under plugin.json:provides: $issues"
        )
    }

    @Test
    fun `commands capability is implicit and rejected in provides`() {
        val text = manifestWithCommands(ManifestSpec(ECHO_COMMAND, provides = """["commands"]"""))
        val issues = rejection(text).issues
        assertTrue(
            issues.any { it.path == "plugin.json:commands" && it.message.contains("declared by the commands key") },
            "expected commands-implicit error: $issues"
        )
    }

    @Test
    fun `unknown capability names are rejected`() {
        val text = manifestWithCommands(ManifestSpec(commands = null, provides = """["gadgets"]"""))
        val issues = rejection(text).issues
        assertTrue(
            issues.any { it.message.contains("gadgets") },
            "expected 'gadgets' to be named in an issue: $issues"
        )
    }

    @Test
    fun `commands capability requires a commands object`() {
        val issues = rejection(manifestWithCommands(ManifestSpec(commands = null))).issues
        assertTrue(
            issues.any { it.message.contains("commands") },
            "expected a missing commands payload error: $issues"
        )
    }

    @Test
    fun `capability payloads and provides must agree in both directions`() {
        val extraPayload = manifestWithCommands(ManifestSpec(ECHO_COMMAND)) {
            stringField("kernels", "data/kernels.json")
        }
        rejection(extraPayload)

        val missingPayload = manifestWithCommands(ManifestSpec(ECHO_COMMAND, provides = """["kernels", "commands"]"""))
        val issues = rejection(missingPayload).issues
        assertTrue(
            issues.any { it.path.startsWith("plugin.json:kernels") },
            "expected plugin.json:kernels payload error: $issues"
        )
    }

    @Test
    fun `capability payload must be a string path`() {
        for (raw in listOf("7", "{}", "[]", "null", "true")) {
            val text = manifestWithCommands(ManifestSpec(ECHO_COMMAND, provides = """["kernels", "commands"]""")) {
                field("kernels", raw)
            }
            val issues = rejection(text).issues
            assertTrue(
                issues.any { it.path.startsWith("plugin.json:kernels") },
                "kernels=$raw produced no plugin.json:kernels issue: $issues"
            )
        }
    }

    // --- commands ---

    @Test
    fun `unknown keys inside a command are rejected`() {
        val typo = manifestWithCommands(
            ManifestSpec("""{"run": {"argv": ["true"], "timeoutMs": 1000, "timeout": 1000}}""")
        )
        val env = manifestWithCommands(
            ManifestSpec("""{"run": {"argv": ["true"], "timeoutMs": 1000, "env": {"A": "1"}}}""")
        )
        for (text in listOf(typo, env)) {
            val issues = rejection(text).issues
            assertTrue(
                issues.any { it.path.startsWith("commands:run") },
                "expected a command issue under commands:run: $issues"
            )
        }
    }

    @Test
    fun `commands must be an object of objects`() {
        val badCommands = listOf("[]", "\"echo\"", "42", "null")
        for (raw in badCommands) {
            rejection(manifestWithCommands(ManifestSpec(raw)))
        }

        val badValues = listOf(
            """{"run": "echo"}""",
            """{"run": 42}""",
            """{"run": []}""",
            """{"run": null}"""
        )
        for (raw in badValues) {
            val issues = rejection(manifestWithCommands(ManifestSpec(raw))).issues
            assertTrue(
                issues.any { it.path.startsWith("commands:run") },
                "bad command value $raw produced no commands:run issue: $issues"
            )
        }
    }

    @Test
    fun `argv must be a non empty array of strings`() {
        val cases = listOf(
            commandJson(argv = "[]"),
            commandJson(argv = """["ok", 1]"""),
            commandJson(argv = """["ok", null]"""),
            commandJson(argv = """[["ok"]]"""),
            commandJson(argv = "\"ok\""),
            commandJson(argv = "null"),
            """{"run": {"timeoutMs": 1000}}"""
        )
        for (commands in cases) {
            val issues = rejection(manifestWithCommands(ManifestSpec(commands))).issues
            assertTrue(
                issues.any { it.path.startsWith("commands:run") },
                "argv case produced no commands:run issue: $issues"
            )
        }
    }

    @Test
    fun `timeout must be present and numeric`() {
        val cases = listOf(
            """{"run": {"argv": ["ok"]}}""",
            commandJson(timeoutMs = "\"1000\""),
            commandJson(timeoutMs = "null"),
            commandJson(timeoutMs = "{}"),
            commandJson(timeoutMs = "[]"),
            commandJson(timeoutMs = "true")
        )
        for (commands in cases) {
            val issues = rejection(manifestWithCommands(ManifestSpec(commands))).issues
            assertTrue(
                issues.any { it.path.startsWith("commands:run") },
                "timeout case produced no commands:run issue: $issues"
            )
        }
    }

    @Test
    fun `timeout must stay inside the supported bounds`() {
        val outOfBounds = listOf(
            "-1",
            "0",
            (PluginCommand.MIN_TIMEOUT_MS - 1).toString(),
            (PluginCommand.MAX_TIMEOUT_MS + 1).toString(),
            Long.MAX_VALUE.toString(),
            "9223372036854775808"
        )
        for (raw in outOfBounds) {
            val issues = rejection(manifestWithCommands(ManifestSpec(commandJson(timeoutMs = raw)))).issues
            assertTrue(
                issues.any { it.path.startsWith("commands:run") },
                "timeoutMs=$raw produced no commands:run issue: $issues"
            )
        }
    }

    @Test
    fun `workdir must be relative`() {
        val absolutePaths = listOf("\"/tmp/out\"", "\"/\"", "\"/home/user/project\"")
        for (raw in absolutePaths) {
            val issues = rejection(manifestWithCommands(ManifestSpec(commandJson(workdir = raw)))).issues
            assertTrue(
                issues.any { it.path.startsWith("commands:run") },
                "workdir=$raw produced no commands:run issue: $issues"
            )
        }

        val wrongTypes = listOf("7", "null", "[]", "{}", "true")
        for (raw in wrongTypes) {
            val issues = rejection(manifestWithCommands(ManifestSpec(commandJson(workdir = raw)))).issues
            assertTrue(
                issues.any { it.path.startsWith("commands:run") },
                "workdir=$raw produced no commands:run issue: $issues"
            )
        }
    }

    @Test
    fun `workdir must not contain parent traversal components`() {
        val traversalPaths = listOf(
            "\"../x\"",
            "\"a/../b\"",
            "\"..\"",
            "\"a/..\"",
            "\"a\\\\..\\\\b\"",
            "\"a\\\\..\\\\..\\\\x\""
        )
        for (raw in traversalPaths) {
            val issues = rejection(manifestWithCommands(ManifestSpec(commandJson(workdir = raw)))).issues
            assertTrue(
                issues.any {
                    it.path.startsWith("commands:run") &&
                        it.message == "workdir must be a relative path inside the plugin directory"
                },
                "workdir=$raw produced no traversal issue: $issues"
            )
        }

        val blank = rejection(manifestWithCommands(ManifestSpec(commandJson(workdir = "\"   \"")))).issues
        assertTrue(
            blank.any { it.path.startsWith("commands:run") && it.message == "workdir must not be blank" },
            "blank workdir produced no blank issue: $blank"
        )
    }

    @Test
    fun `outputs must be an array of strings`() {
        val cases = listOf("\"plan.json\"", "[\"plan.json\", 1]", "[null]", "null", "{}")
        for (raw in cases) {
            val issues = rejection(manifestWithCommands(ManifestSpec(commandJson(outputs = raw)))).issues
            assertTrue(
                issues.any { it.path.startsWith("commands:run") },
                "outputs=$raw produced no commands:run issue: $issues"
            )
        }
    }

    // --- identity ---

    @Test
    fun `id must match the lowercase identifier pattern`() {
        val badIds = listOf(
            "",
            "   ",
            "GpuLab",
            "gpu lab",
            "gpu.lab",
            "-gpu",
            "_gpu",
            "a",
            "a" + "b".repeat(32)
        )
        for (id in badIds) {
            val issues = rejection(manifestWithCommands(ManifestSpec(ECHO_COMMAND, id = id))).issues
            assertTrue(
                issues.any { it.path == "plugin.json:id" },
                "id='$id' produced no plugin.json:id issue: $issues"
            )
        }
    }

    @Test
    fun `name must not be blank`() {
        for (name in listOf("", "   ")) {
            val issues = rejection(manifestWithCommands(ManifestSpec(ECHO_COMMAND, name = name))).issues
            assertTrue(
                issues.any { it.path == "plugin.json:name" },
                "name='$name' produced no plugin.json:name issue: $issues"
            )
        }
    }

    @Test
    fun `an empty object reports every required field`() {
        val issues = rejection("{}").issues
        for (field in listOf("id", "name", "apiVersion", "provides")) {
            assertTrue(
                issues.any { it.path == "plugin.json:$field" && it.severity == Severity.ERROR },
                "missing plugin.json:$field error for an empty manifest: $issues"
            )
        }
    }

    // --- duplicate keys ---

    @Test
    fun `duplicate json keys keep the last value and do not throw`() {
        // Gson's JsonParser materialises a JsonObject backed by a LinkedTreeMap, so a repeated key
        // silently overwrites the earlier value and the parser never sees a duplicate. Observed
        // behaviour: last wins and the document is accepted. Rejecting duplicates would need a
        // streaming JsonReader, which the contract does not use. Pinned so a future change shows up
        // here.
        val text = """
            {
              "id": "first-lab",
              "id": "second-lab",
              "name": "GPU lab",
              "apiVersion": 1,
              "provides": [],
              "commands": {"run": {"argv": ["true"], "timeoutMs": 1000}}
            }
        """.trimIndent()
        val result = parse(text)
        assertTrue(result is ManifestParseResult.Ok, "duplicate keys must not make the parse fail: $result")
        assertEquals("second-lab", (result as ManifestParseResult.Ok).manifest.id)
    }

    // --- issue paths ---

    @Test
    fun `issue paths follow the documented convention`() {
        val unknownKey = rejection(manifestWithCommands(ManifestSpec(ECHO_COMMAND)) { field("zzz", "1") }).issues
        assertTrue(unknownKey.any { it.path == "plugin.json" }, "unknown key path: $unknownKey")

        val blankId = rejection(manifestWithCommands(ManifestSpec(ECHO_COMMAND, id = ""))).issues
        assertTrue(blankId.any { it.path == "plugin.json:id" }, "blank id path: $blankId")

        val emptyArgv = rejection(manifestWithCommands(ManifestSpec(commandJson(argv = "[]")))).issues
        assertTrue(
            emptyArgv.any { it.path.startsWith("commands:run") },
            "command issue path must start with commands:run: $emptyArgv"
        )
    }

    // --- gates ---

    private fun parse(text: String): ManifestParseResult =
        assertDoesNotThrow<ManifestParseResult>(
            { parser.parse(text) },
            "parse() threw for ${preview(text)}"
        )

    private fun rejection(text: String): ManifestParseResult.Failed {
        val result = parse(text)
        val failed = result as? ManifestParseResult.Failed
        assertTrue(failed != null, "expected Failed for ${preview(text)}, got $result")
        val checked = requireNotNull(failed)
        assertTrue(
            checked.issues.any { it.severity == Severity.ERROR },
            "Failed without an ERROR for ${preview(text)}: ${checked.issues}"
        )
        return checked
    }

    private fun preview(text: String): String {
        val flat = text.replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t")
        return if (flat.length <= 70) "\"$flat\"" else "\"${flat.take(67)}...\""
    }

    // --- manifest text builder ---

    /** Raw-JSON builder: every field is a JSON fragment so tests can bend types freely. */
    private class ManifestText {
        private val fields = mutableListOf<String>()

        fun field(key: String, rawJson: String) {
            fields.add("\"$key\": $rawJson")
        }

        fun stringField(key: String, value: String) = field(key, "\"$value\"")

        override fun toString(): String = "{ ${fields.joinToString(", ")} }"
    }

    private fun manifest(block: ManifestText.() -> Unit): String =
        ManifestText().apply(block).toString()

    /**
     * Field values for [manifestWithCommands]. [commands] is a raw JSON fragment for the `commands`
     * object; `null` omits the payload so tests can pin a missing-capability error.
     */
    private data class ManifestSpec(
        val commands: String? = ECHO_COMMAND,
        val provides: String = """[]""",
        val apiVersion: String = "1",
        val id: String = "gpu-lab",
        val name: String = "GPU lab"
    )

    private fun manifestWithCommands(
        spec: ManifestSpec = ManifestSpec(),
        block: ManifestText.() -> Unit = {}
    ): String = manifest {
        stringField("id", spec.id)
        stringField("name", spec.name)
        field("apiVersion", spec.apiVersion)
        field("provides", spec.provides)
        val commands = spec.commands
        if (commands != null) {
            field("commands", commands)
        }
        block()
    }

    private fun commandJson(
        argv: String = """["ok"]""",
        timeoutMs: String? = "1000",
        workdir: String? = null,
        outputs: String? = null
    ): String {
        val fields = mutableListOf("\"argv\": $argv")
        if (timeoutMs != null) {
            fields.add("\"timeoutMs\": $timeoutMs")
        }
        if (workdir != null) {
            fields.add("\"workdir\": $workdir")
        }
        if (outputs != null) {
            fields.add("\"outputs\": $outputs")
        }
        return """{"run": { ${fields.joinToString(", ")} }}"""
    }

    private companion object {
        const val ECHO_COMMAND = """{"run": {"argv": ["echo", "ok"], "timeoutMs": 1000}}"""
    }
}
