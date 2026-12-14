/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.command

import com.gpudev.projectplugin.load.CommandRequest
import com.gpudev.projectplugin.load.CommandResult
import com.gpudev.projectplugin.load.CommandRunner
import com.gpudev.projectplugin.manifest.PluginCommand
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class PluginCommandRunnerTest {

    private class RecordingRunner(private val respond: (CommandRequest) -> CommandResult) : CommandRunner {
        var captured: CommandRequest? = null
            private set

        override fun run(request: CommandRequest): CommandResult {
            captured = request
            return respond(request)
        }
    }

    private fun command(
        argv: List<String> = listOf("tool", "--out", "{out}", "--project", "{project}"),
        workdir: String = ".",
        outputs: List<String> = listOf("report.json")
    ): PluginCommand = PluginCommand(argv = argv, workdir = workdir, timeoutMs = 5_000, outputs = outputs)

    private fun outArg(request: CommandRequest): Path {
        val index = request.argv.indexOf("--out")
        assertTrue(index >= 0 && index + 1 < request.argv.size, "missing --out in ${request.argv}")
        return Path.of(request.argv[index + 1])
    }

    @Test
    fun `a successful run returns streams and the temp output path`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        val tempDir = work.resolve("tmp")
        val recorder = RecordingRunner { CommandResult(0, "done\n", "warn\n") }

        val result = PluginCommandRunner(recorder) { tempDir }.run(
            pluginDir, "analyze", command(), work.resolve("project")
        )

        val ok = assertInstanceOf(PluginCommandRunResult.Ok::class.java, result)
        assertEquals(0, ok.exitCode)
        assertEquals("done\n", ok.stdout)
        assertEquals("warn\n", ok.stderr)
        assertEquals(tempDir.toAbsolutePath().normalize().resolve("report.json"), ok.outFile)
        assertEquals(ok.outFile, outArg(recorder.captured!!))
        assertEquals(5_000L, recorder.captured!!.timeoutMs)
    }

    @Test
    fun `renders out project plugin and temp variables`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        val scripts = Files.createDirectories(pluginDir.resolve("scripts"))
        val projectPath = work.resolve("project").toAbsolutePath().normalize()
        val tempDir = work.resolve("tmp")
        val cmd = command(
            argv = listOf(
                "tool", "--out", "{out}", "--project", "{project}",
                "--plugin", "{plugin}", "--temp", "{temp}", "--unknown", "{nope}"
            ),
            workdir = "scripts"
        )
        val recorder = RecordingRunner { CommandResult(0, "", "") }

        val result = PluginCommandRunner(recorder) { tempDir }.run(pluginDir, "analyze", cmd, projectPath)

        assertInstanceOf(PluginCommandRunResult.Ok::class.java, result)
        val expectedTemp = tempDir.toAbsolutePath().normalize()
        val request = recorder.captured!!
        assertEquals(
            listOf(
                "tool",
                "--out", expectedTemp.resolve("report.json").toString(),
                "--project", projectPath.toString(),
                "--plugin", pluginDir.toAbsolutePath().normalize().toString(),
                "--temp", expectedTemp.toString(),
                "--unknown", "{nope}"
            ),
            request.argv
        )
        assertEquals(scripts.toRealPath(), request.workdir)
    }

    @Test
    fun `empty argv is rejected before running anything`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        val recorder = RecordingRunner { error("must not run") }

        val result = PluginCommandRunner(recorder) { work.resolve("tmp") }
            .run(pluginDir, "empty", command(argv = emptyList()), work.resolve("project"))

        val failed = assertInstanceOf(PluginCommandRunResult.Failed::class.java, result)
        assertTrue(failed.message.contains("empty argv"))
    }

    @Test
    fun `a workdir escaping the plugin directory fails`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        Files.createDirectories(work.resolve("outside"))
        val recorder = RecordingRunner { error("must not run") }

        val result = PluginCommandRunner(recorder) { work.resolve("tmp") }
            .run(pluginDir, "escape", command(workdir = "../outside"), work.resolve("project"))

        val failed = assertInstanceOf(PluginCommandRunResult.Failed::class.java, result)
        assertTrue(failed.message.contains("unusable workdir"))
    }

    @Test
    fun `a workdir that is a file fails`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        Files.writeString(pluginDir.resolve("not-a-dir"), "x")
        val recorder = RecordingRunner { error("must not run") }

        val result = PluginCommandRunner(recorder) { work.resolve("tmp") }
            .run(pluginDir, "notdir", command(workdir = "not-a-dir"), work.resolve("project"))

        val failed = assertInstanceOf(PluginCommandRunResult.Failed::class.java, result)
        assertTrue(failed.message.contains("unusable workdir"))
    }

    @Test
    fun `a command using log without a log file fails clearly`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        val recorder = RecordingRunner { error("must not run") }
        val cmd = command(argv = listOf("tool", "--log", "{log}"))

        val result = PluginCommandRunner(recorder) { work.resolve("tmp") }
            .run(pluginDir, "needs-log", cmd, work.resolve("project"))

        val failed = assertInstanceOf(PluginCommandRunResult.Failed::class.java, result)
        assertTrue(failed.message.contains("{log}"))
        assertEquals("", failed.stdout)
        assertEquals("", failed.stderr)
    }

    @Test
    fun `a command using log renders the provided log path`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        val logFile = work.resolve("run.log").toAbsolutePath().normalize()
        val tempDir = work.resolve("tmp")
        val recorder = RecordingRunner { CommandResult(0, "", "") }
        val cmd = command(argv = listOf("tool", "--log", "{log}"))

        val result = PluginCommandRunner(recorder) { tempDir }
            .run(pluginDir, "with-log", cmd, work.resolve("project"), logFile)

        assertInstanceOf(PluginCommandRunResult.Ok::class.java, result)
        assertEquals(listOf("tool", "--log", logFile.toString()), recorder.captured!!.argv)
    }

    @Test
    fun `a non-zero exit fails with exit code and streams`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        val recorder = RecordingRunner { CommandResult(7, "bad\noutput", "boom\n") }

        val result = PluginCommandRunner(recorder) { work.resolve("tmp") }
            .run(pluginDir, "fail", command(), work.resolve("project"))

        val failed = assertInstanceOf(PluginCommandRunResult.Failed::class.java, result)
        assertTrue(failed.message.contains("exit 7"))
        assertTrue(failed.message.contains("bad output"))
        assertTrue(failed.message.contains("boom"))
        assertEquals("bad\noutput", failed.stdout)
        assertEquals("boom\n", failed.stderr)
    }

    @Test
    fun `a non-zero exit keeps the flattened tail of long stderr`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        val stderr = "early details\n" + "x".repeat(250) + "\nfinal reason: missing kernel\n"
        val recorder = RecordingRunner { CommandResult(3, "", stderr) }

        val result = PluginCommandRunner(recorder) { work.resolve("tmp") }
            .run(pluginDir, "fail", command(), work.resolve("project"))

        val failed = assertInstanceOf(PluginCommandRunResult.Failed::class.java, result)
        assertTrue(failed.message.contains("exit 3"))
        assertTrue(failed.message.contains("..."))
        assertTrue(failed.message.contains("final reason: missing kernel"))
        assertTrue(!failed.message.contains("early details"))
        assertEquals(stderr, failed.stderr)
    }

    @Test
    fun `a non-zero exit redacts secret-looking assignments from the summary only`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        val stderr = "login failed with TOKEN=fake-token-123 and API_KEY=fake-key-456\n"
        val recorder = RecordingRunner { CommandResult(2, "PASSWORD=fake-pass-789\n", stderr) }

        val result = PluginCommandRunner(recorder) { work.resolve("tmp") }
            .run(pluginDir, "fail", command(), work.resolve("project"))

        val failed = assertInstanceOf(PluginCommandRunResult.Failed::class.java, result)
        assertTrue(failed.message.contains("TOKEN=***"))
        assertTrue(failed.message.contains("API_KEY=***"))
        assertTrue(failed.message.contains("PASSWORD=***"))
        assertTrue(!failed.message.contains("fake-token-123"))
        assertTrue(!failed.message.contains("fake-key-456"))
        assertTrue(!failed.message.contains("fake-pass-789"))
        assertEquals("PASSWORD=fake-pass-789\n", failed.stdout)
        assertEquals(stderr, failed.stderr)
    }

    @Test
    fun `a runner exception becomes a failure`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        val recorder = RecordingRunner { throw IllegalStateException("broken") }

        val result = PluginCommandRunner(recorder) { work.resolve("tmp") }
            .run(pluginDir, "crash", command(), work.resolve("project"))

        val failed = assertInstanceOf(PluginCommandRunResult.Failed::class.java, result)
        assertTrue(failed.message.contains("broken"))
    }

    @Test
    fun `a runner exception redacts secret-looking assignments in its message`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        val recorder = RecordingRunner { throw IllegalStateException("launch failed: KEY=fake-key") }

        val result = PluginCommandRunner(recorder) { work.resolve("tmp") }
            .run(pluginDir, "crash", command(), work.resolve("project"))

        val failed = assertInstanceOf(PluginCommandRunResult.Failed::class.java, result)
        assertTrue(failed.message.contains("KEY=***"))
        assertTrue(!failed.message.contains("fake-key"))
    }

    @Test
    fun `output path is sanitized to the file name inside temp`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        val tempDir = work.resolve("tmp")
        val recorder = RecordingRunner { CommandResult(0, "", "") }

        val result = PluginCommandRunner(recorder) { tempDir }.run(
            pluginDir, "write", command(outputs = listOf("../../evil/report.json")), work.resolve("project")
        )

        val ok = assertInstanceOf(PluginCommandRunResult.Ok::class.java, result)
        assertEquals(tempDir.toAbsolutePath().normalize().resolve("report.json"), ok.outFile)
    }

    @Test
    fun `dot output names fall back to the default output file`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        val tempDir = work.resolve("tmp")
        val recorder = RecordingRunner { CommandResult(0, "", "") }

        val dotted = PluginCommandRunner(recorder) { tempDir }.run(
            pluginDir, "dot", command(outputs = listOf(".")), work.resolve("project")
        )
        val dotdot = PluginCommandRunner(recorder) { tempDir }.run(
            pluginDir, "dotdot", command(outputs = listOf("..")), work.resolve("project")
        )
        val none = PluginCommandRunner(recorder) { tempDir }.run(
            pluginDir, "none", command(outputs = emptyList()), work.resolve("project")
        )

        val expected = tempDir.toAbsolutePath().normalize().resolve(PluginCommandRunner.DEFAULT_OUTPUT)
        assertEquals(expected, assertInstanceOf(PluginCommandRunResult.Ok::class.java, dotted).outFile)
        assertEquals(expected, assertInstanceOf(PluginCommandRunResult.Ok::class.java, dotdot).outFile)
        assertEquals(expected, assertInstanceOf(PluginCommandRunResult.Ok::class.java, none).outFile)
    }

    @Test
    fun `a temp directory failure becomes a failure`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        val recorder = RecordingRunner { error("must not run") }

        val result = PluginCommandRunner(recorder) { throw IllegalStateException("no temp") }
            .run(pluginDir, "tempfail", command(), work.resolve("project"))

        val failed = assertInstanceOf(PluginCommandRunResult.Failed::class.java, result)
        assertTrue(failed.message.contains("temp directory"))
    }
}
