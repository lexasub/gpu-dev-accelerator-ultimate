/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.cli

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
    fun `quiet hides warning lines but keeps errors and the summary`() {
        val plugin = writePlugin("quiet", name = "N".repeat(81), extraKernelKey = "notes")

        val loud = runCli(plugin.toString())
        val quiet = runCli(plugin.toString(), "--quiet")

        assertTrue(loud.text.contains("error:"), loud.text)
        assertTrue(loud.text.contains("warning:"), loud.text)
        assertFalse(quiet.text.contains("warning:"), quiet.text)
        assertTrue(quiet.text.contains("error:"), quiet.text)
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
    fun `run never throws on any command line`() {
        val plugin = writePlugin("never-throws")
        val missing = tempDir.resolve("absent")
        val cases = listOf(
            emptyList(),
            listOf("--quiet"),
            listOf(plugin.toString()),
            listOf(plugin.toString(), "--quiet"),
            listOf(plugin.toString(), plugin.toString()),
            listOf(missing.toString()),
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

    private fun lastLine(text: String): String =
        text.trim().lines().last()

    private data class CliResult(val code: Int, val text: String)
}
