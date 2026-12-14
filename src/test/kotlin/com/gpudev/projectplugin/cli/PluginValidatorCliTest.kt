/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.cli

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * Drives the CLI exactly as CI does: call [PluginValidatorCli.run], read the returned code and the
 * text it wrote. No process is started, nothing is printed to the real console, and every plugin
 * fixture lives in a temporary directory.
 */
class PluginValidatorCliTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `no arguments prints usage and returns the usage code`() {
        val result = runCli()

        assertEquals(PluginValidatorCli.EXIT_USAGE, result.code)
        assertTrue(result.text.contains("usage: plugin-validator <pluginDir> [--quiet]"), result.text)
    }

    @Test
    fun `two directories print usage and return the usage code`() {
        val first = writePlugin("first")
        val second = writePlugin("second")

        val result = runCli(first.toString(), second.toString())

        assertEquals(PluginValidatorCli.EXIT_USAGE, result.code)
        assertTrue(result.text.contains("usage:"), result.text)
    }

    @Test
    fun `valid plugin returns ok and prints the summary`() {
        val plugin = writePlugin("valid")

        val result = runCli(plugin.toString())

        assertEquals(PluginValidatorCli.EXIT_OK, result.code)
        assertFalse(result.text.contains("failed:"), result.text)
        assertTrue(lastLine(result.text).startsWith("ok: "), result.text)
        assertTrue(lastLine(result.text).endsWith("issue(s)"), result.text)
    }

    @Test
    fun `bad id returns invalid and names the id field`() {
        val plugin = writePlugin("bad-id", id = "Bad_ID")

        val result = runCli(plugin.toString())

        assertEquals(PluginValidatorCli.EXIT_INVALID, result.code)
        assertTrue(result.text.contains("error:"), result.text)
        assertTrue(result.text.contains("plugin.json:id"), result.text)
        assertTrue(lastLine(result.text).startsWith("failed: "), result.text)
    }

    @Test
    fun `quiet hides warning lines but keeps the summary`() {
        val plugin = writePlugin("quiet", name = "Quiet Plugin", extraKernelKey = "notes")

        val loud = runCli(plugin.toString())
        val quiet = runCli(plugin.toString(), "--quiet")

        assertTrue(loud.text.contains("warning:"), loud.text)
        assertFalse(quiet.text.contains("warning:"), quiet.text)
        assertEquals(loud.code, quiet.code)
        assertEquals(lastLine(loud.text), lastLine(quiet.text))
    }

    @Test
    fun `missing directory is an invalid result, not a crash`() {
        val missing = tempDir.resolve("does-not-exist")

        val result = runCli(missing.toString())

        assertEquals(PluginValidatorCli.EXIT_INVALID, result.code)
        assertTrue(result.text.contains("error:"), result.text)
        assertFalse(result.text.contains("Exception"), result.text)
    }

    @Test
    fun `help flags print options and exit codes and return ok`() {
        listOf("--help", "-h").forEach { flag ->
            val result = runCli(flag)

            assertEquals(PluginValidatorCli.EXIT_OK, result.code, flag)
            assertTrue(result.text.contains("usage:"), result.text)
            assertTrue(result.text.contains("--json"), result.text)
            assertTrue(result.text.contains("--strict"), result.text)
            assertTrue(result.text.contains("--quiet"), result.text)
            assertTrue(result.text.contains("--github"), result.text)
            assertTrue(result.text.contains("example:"), result.text)
            assertTrue(result.text.contains("plugin-validator ./my-plugin"), result.text)
            assertTrue(result.text.contains("plugin-relative"), result.text)
            assertTrue(result.text.contains("plugin.json:id"), result.text)
            assertTrue(result.text.contains("exit codes:"), result.text)
        }
    }

    @Test
    fun `unknown flag is a usage error`() {
        val plugin = writePlugin("unknown-flag")

        val result = runCli(plugin.toString(), "--bogus")

        assertEquals(PluginValidatorCli.EXIT_USAGE, result.code)
        assertTrue(result.text.contains("--bogus"), result.text)
        assertTrue(result.text.contains("usage:"), result.text)
    }

    @Test
    fun `json on a valid plugin reports ok with the expected schema`() {
        val plugin = writePlugin("json-valid")

        val result = runCli(plugin.toString(), "--json")

        assertEquals(PluginValidatorCli.EXIT_OK, result.code)
        val json = parseJson(result.text)
        assertEquals("plugin-validator", json.get("tool").asString)
        assertEquals(1, json.get("version").asInt)
        assertEquals(plugin.toString(), json.get("directory").asString)
        assertTrue(json.get("valid").asBoolean)
        assertEquals(PluginValidatorCli.EXIT_OK, json.get("exitCode").asInt)
        val summary = json.getAsJsonObject("summary")
        assertEquals(0, summary.get("errors").asInt)
        assertEquals(0, summary.get("warnings").asInt)
        assertEquals(0, summary.get("issues").asInt)
        assertEquals(0, json.getAsJsonArray("issues").size())
    }

    @Test
    fun `json on warnings keeps ok unless strict is set`() {
        val plugin = writePlugin("json-warn", extraKernelKey = "notes")

        val normal = runCli(plugin.toString(), "--json")
        val strict = runCli(plugin.toString(), "--json", "--strict")

        assertEquals(PluginValidatorCli.EXIT_OK, normal.code)
        val normalJson = parseJson(normal.text)
        assertTrue(normalJson.get("valid").asBoolean)
        assertEquals(PluginValidatorCli.EXIT_OK, normalJson.get("exitCode").asInt)
        val summary = normalJson.getAsJsonObject("summary")
        assertEquals(0, summary.get("errors").asInt)
        assertTrue(summary.get("warnings").asInt > 0, normal.text)
        assertTrue(summary.get("issues").asInt > 0, normal.text)
        assertTrue(
            normalJson.getAsJsonArray("issues").any { it.asJsonObject.get("severity").asString == "warning" },
            normal.text
        )

        assertEquals(PluginValidatorCli.EXIT_INVALID, strict.code)
        val strictJson = parseJson(strict.text)
        assertFalse(strictJson.get("valid").asBoolean)
        assertEquals(PluginValidatorCli.EXIT_INVALID, strictJson.get("exitCode").asInt)
        assertEquals(0, strictJson.getAsJsonObject("summary").get("errors").asInt)
    }

    @Test
    fun `quiet with json keeps warnings in the json summary and issues`() {
        val plugin = writePlugin("json-quiet-warn", extraKernelKey = "notes")

        val loud = runCli(plugin.toString(), "--json")
        val quiet = runCli(plugin.toString(), "--json", "--quiet")

        val loudJson = parseJson(loud.text)
        val quietJson = parseJson(quiet.text)
        assertEquals(loud.code, quiet.code)
        assertEquals(loudJson.getAsJsonObject("summary"), quietJson.getAsJsonObject("summary"))
        assertTrue(quietJson.getAsJsonObject("summary").get("warnings").asInt > 0, quiet.text)
        assertEquals(loudJson.getAsJsonArray("issues"), quietJson.getAsJsonArray("issues"))
        assertTrue(
            quietJson.getAsJsonArray("issues").any { it.asJsonObject.get("severity").asString == "warning" },
            quiet.text
        )
    }

    @Test
    fun `strict text mode fails on warnings and keeps the summary format`() {
        val plugin = writePlugin("strict-text", extraKernelKey = "notes")

        val result = runCli(plugin.toString(), "--strict")

        assertEquals(PluginValidatorCli.EXIT_INVALID, result.code)
        assertTrue(lastLine(result.text).startsWith("failed: 0 error(s), "), result.text)
    }

    @Test
    fun `json on an invalid plugin carries the issues`() {
        val plugin = writePlugin("json-invalid", id = "Bad_ID")

        val result = runCli(plugin.toString(), "--json")

        assertEquals(PluginValidatorCli.EXIT_INVALID, result.code)
        val json = parseJson(result.text)
        assertFalse(json.get("valid").asBoolean)
        assertEquals(PluginValidatorCli.EXIT_INVALID, json.get("exitCode").asInt)
        assertEquals(plugin.toString(), json.get("directory").asString)
        assertTrue(json.getAsJsonObject("summary").get("errors").asInt > 0, result.text)
        assertTrue(
            json.getAsJsonArray("issues").any {
                val issue = it.asJsonObject
                issue.get("severity").asString == "error" && issue.get("path").asString == "plugin.json:id"
            },
            result.text
        )
    }

    @Test
    fun `json on a missing directory is invalid with the error issue`() {
        val missing = tempDir.resolve("does-not-exist")

        val result = runCli(missing.toString(), "--json")

        assertEquals(PluginValidatorCli.EXIT_INVALID, result.code)
        val json = parseJson(result.text)
        assertEquals(missing.toString(), json.get("directory").asString)
        assertFalse(json.get("valid").asBoolean)
        assertEquals(PluginValidatorCli.EXIT_INVALID, json.get("exitCode").asInt)
        val issue = json.getAsJsonArray("issues")[0].asJsonObject
        assertEquals("error", issue.get("severity").asString)
        assertEquals(missing.toString(), issue.get("path").asString)
        assertEquals("plugin directory does not exist", issue.get("message").asString)
    }

    @Test
    fun `json on usage errors reports exit code two`() {
        val noArgs = runCli("--json")
        val unknown = runCli("--json", "--bogus")
        val plugin = writePlugin("json-usage")
        val twoDirs = runCli(plugin.toString(), plugin.toString(), "--json")

        listOf(noArgs, unknown, twoDirs).forEach { result ->
            assertEquals(PluginValidatorCli.EXIT_USAGE, result.code)
            val json = parseJson(result.text)
            assertEquals("plugin-validator", json.get("tool").asString)
            assertEquals(1, json.get("version").asInt)
            assertTrue(json.has("directory"), result.text)
            assertFalse(json.get("valid").asBoolean)
            assertEquals(PluginValidatorCli.EXIT_USAGE, json.get("exitCode").asInt)
            assertTrue(json.getAsJsonObject("summary").get("errors").asInt >= 1, result.text)
            assertTrue(json.getAsJsonArray("issues").size() >= 1, result.text)
        }
        assertTrue(
            parseJson(unknown.text).getAsJsonArray("issues")[0].asJsonObject.get("message").asString
                .contains("--bogus"),
            unknown.text
        )
    }

    @Test
    fun `github annotations include the file and array index as line`() {
        val plugin = writePlugin("github-invalid")
        Files.writeString(
            plugin.resolve("data/kernels.json"),
            """
                {
                  "sources": ["kernels/**/*.cu"],
                  "artifacts": ["build/*/bin/demo-runner"],
                  "patterns": [
                    {"regex": "gemm_f16_.*", "source": "kernels"},
                    {"regex": "gemm_f32_.*", "source": "kernels"},
                    {"regex": "", "source": "kernels"}
                  ]
                }
            """.trimIndent()
        )

        val result = runCli(plugin.toString(), "--github")

        assertEquals(PluginValidatorCli.EXIT_INVALID, result.code)
        val lines = result.text.trim().lines()
        assertTrue(
            lines.contains(
                "::error file=data/kernels.json,line=2::must be a non-blank string"
            ),
            result.text
        )
    }

    @Test
    fun `github warnings exit ok unless strict`() {
        val plugin = writePlugin("github-warn", extraKernelKey = "notes")

        val normal = runCli(plugin.toString(), "--github")
        val strict = runCli(plugin.toString(), "--github", "--strict")

        assertEquals(PluginValidatorCli.EXIT_OK, normal.code)
        assertTrue(
            normal.text.trim().lines().contains(
                "::warning file=data/kernels.json::unknown key 'notes'"
            ),
            normal.text
        )
        assertEquals(PluginValidatorCli.EXIT_INVALID, strict.code)
    }

    @Test
    fun `github annotations escape workflow command characters in messages`() {
        val plugin = writePlugin("github-escape")
        Files.writeString(
            plugin.resolve("data/kernels.json"),
            """
                {
                  "sources": ["kernels/**/*.cu"],
                  "artifacts": ["build/*/bin/demo-runner"],
                  "patterns": [{"regex": "[\n\r%", "source": "kernels"}]
                }
            """.trimIndent()
        )

        val result = runCli(plugin.toString(), "--github")

        assertEquals(PluginValidatorCli.EXIT_INVALID, result.code)
        val lines = result.text.trim().lines()
        assertEquals(1, lines.size, result.text)
        val annotation = lines.single()
        assertTrue(annotation.startsWith("::error file=data/kernels.json,line=0::"), annotation)
        assertTrue(annotation.contains("%25"), annotation)
        assertTrue(annotation.contains("%0A"), annotation)
        assertTrue(annotation.contains("%0D"), annotation)
    }

    @Test
    fun `run never throws on any command line`() {
        val plugin = writePlugin("never-throws")
        val missing = tempDir.resolve("absent")
        val cases = listOf(
            emptyList(),
            listOf("--quiet"),
            listOf("--help"),
            listOf("-h"),
            listOf("--json"),
            listOf("--strict"),
            listOf("--bogus"),
            listOf(plugin.toString()),
            listOf(plugin.toString(), "--quiet"),
            listOf(plugin.toString(), "--json"),
            listOf(plugin.toString(), "--json", "--strict"),
            listOf(plugin.toString(), "--github"),
            listOf(plugin.toString(), "--github", "--strict"),
            listOf(plugin.toString(), plugin.toString()),
            listOf(missing.toString()),
            listOf(missing.toString(), "--json"),
        )

        cases.forEach { args ->
            assertDoesNotThrow<Int>(
                { PluginValidatorCli.run(args, StringBuilder()) },
                "run($args) threw"
            )
        }
    }

    private fun runCli(vararg args: String): CliResult {
        val out = StringBuilder()
        val code = PluginValidatorCli.run(args.toList(), out)
        return CliResult(code, out.toString())
    }

    private fun writePlugin(
        dirName: String,
        id: String = "demo",
        name: String = "Demo project plugin",
        extraKernelKey: String? = null
    ): Path {
        val root = Files.createDirectories(tempDir.resolve(dirName))
        Files.createDirectories(root.resolve("data"))
        Files.writeString(root.resolve("plugin.json"), manifest(id, name))
        Files.writeString(root.resolve("data/kernels.json"), kernels(extraKernelKey))
        return root
    }

    private fun manifest(id: String, name: String): String = """
        {
          "id": "$id",
          "name": "$name",
          "apiVersion": 1,
          "provides": ["kernels"],
          "kernels": "data/kernels.json"
        }
    """.trimIndent()

    private fun kernels(extraKey: String? = null): String {
        val base = """
            {
              "sources": ["kernels/**/*.cu"],
              "artifacts": ["build/*/bin/demo-runner"],
              "patterns": [{"regex": "gemm_f16_.*", "source": "kernels"}]
            }
        """.trimIndent()
        if (extraKey == null) {
            return base
        }
        return base.removeSuffix("}").trimEnd() + ",\n  \"$extraKey\": \"note\"\n}"
    }

    private fun parseJson(text: String): JsonObject =
        JsonParser.parseString(text.trim()).asJsonObject

    private fun lastLine(text: String): String =
        text.trim().lines().last()

    private data class CliResult(val code: Int, val text: String)
}
