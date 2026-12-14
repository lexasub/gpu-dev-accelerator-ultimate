/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.ui

import com.gpudev.projectplugin.load.CommandRequest
import com.gpudev.projectplugin.load.CommandResult
import com.gpudev.projectplugin.load.CommandRunner
import com.gpudev.projectplugin.manifest.PluginCommand
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

private val REPORT_JSON = """
{
  "schema": 1,
  "source": "decode.log",
  "counters": { "lines_scanned": 42 }
}
""".trimIndent()

class TransportReportRunnerTest {

    private class RecordingRunner(private val respond: (CommandRequest) -> CommandResult) : CommandRunner {
        var captured: CommandRequest? = null
            private set

        override fun run(request: CommandRequest): CommandResult {
            captured = request
            return respond(request)
        }
    }

    private fun command(workdir: String = ".", output: String = "transport-report.json"): PluginCommand =
        PluginCommand(
            argv = listOf(
                "report", "--out", "{out}", "--project", "{project}", "--plugin", "{plugin}", "--temp", "{temp}"
            ),
            workdir = workdir,
            timeoutMs = 5_000,
            outputs = listOf(output)
        )

    private fun fixedTemp(dir: Path): TransportTempDirectory = TransportTempDirectory { dir }

    private fun outArg(request: CommandRequest): Path {
        val index = request.argv.indexOf("--out")
        assertTrue(index >= 0 && index + 1 < request.argv.size, "missing --out in ${request.argv}")
        return Path.of(request.argv[index + 1])
    }

    @Test
    fun `renders placeholders and parses the report written to out`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        val scripts = Files.createDirectories(pluginDir.resolve("scripts"))
        val projectPath = work.resolve("project").toAbsolutePath().normalize()
        val tempDir = work.resolve("tmp")
        val commands = mapOf(TransportReportRunner.DEFAULT_COMMAND to command(workdir = "scripts", output = "scan.json"))
        val recorder = RecordingRunner { request ->
            Files.writeString(outArg(request), REPORT_JSON)
            CommandResult(0, "command stdout\n", "")
        }

        val result = TransportReportRunner(recorder, fixedTemp(tempDir)).run(pluginDir, commands, projectPath)

        val ok = assertInstanceOf(TransportRunResult.Ok::class.java, result)
        assertEquals(1, ok.report.schema)
        assertEquals("decode.log", ok.report.source)
        assertEquals(42L, ok.report.counters.linesScanned)
        assertEquals("command stdout\n", ok.stdout)
        assertEquals("", ok.stderr)

        val request = recorder.captured!!
        val expectedTemp = tempDir.toAbsolutePath().normalize()
        assertEquals(
            listOf(
                "report",
                "--out", expectedTemp.resolve("scan.json").toString(),
                "--project", projectPath.toString(),
                "--plugin", pluginDir.toAbsolutePath().normalize().toString(),
                "--temp", expectedTemp.toString()
            ),
            request.argv
        )
        assertEquals(scripts.toRealPath(), request.workdir)
        assertEquals(5_000L, request.timeoutMs)
        assertEquals(REPORT_JSON, Files.readString(outArg(request)))
    }

    @Test
    fun `a missing command fails before running anything`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        val commands = mapOf(TransportReportRunner.DEFAULT_COMMAND to command())
        val recorder = RecordingRunner { CommandResult(0, "", "") }

        val result = TransportReportRunner(recorder, fixedTemp(work.resolve("tmp")))
            .run(pluginDir, commands, work, commandName = "other")

        val failure = assertInstanceOf(TransportRunResult.Failed::class.java, result)
        assertTrue(failure.message.contains("other"), failure.message)
        assertTrue(failure.message.contains(TransportReportRunner.DEFAULT_COMMAND), failure.message)
        assertNull(recorder.captured)
    }

    @Test
    fun `a non-zero exit reports the exit code and both streams`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        val commands = mapOf(TransportReportRunner.DEFAULT_COMMAND to command())

        val result = TransportReportRunner(
            RecordingRunner { CommandResult(3, "partial stdout", "bad flag\n") },
            fixedTemp(work.resolve("tmp"))
        ).run(pluginDir, commands, work)

        val failure = assertInstanceOf(TransportRunResult.Failed::class.java, result)
        assertTrue(failure.message.contains("3"), failure.message)
        assertTrue(failure.message.contains("partial stdout"), failure.message)
        assertTrue(failure.message.contains("bad flag"), failure.message)
        assertEquals("partial stdout", failure.stdout)
        assertEquals("bad flag\n", failure.stderr)
    }

    @Test
    fun `a successful command without an output file fails clearly`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        val commands = mapOf(TransportReportRunner.DEFAULT_COMMAND to command())

        val result = TransportReportRunner(
            RecordingRunner { CommandResult(0, "done", "") },
            fixedTemp(work.resolve("tmp"))
        ).run(pluginDir, commands, work)

        val failure = assertInstanceOf(TransportRunResult.Failed::class.java, result)
        assertTrue(failure.message.contains("was not created"), failure.message)
        assertEquals("done", failure.stdout)
    }

    @Test
    fun `an invalid report fails with the parser message`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        val commands = mapOf(TransportReportRunner.DEFAULT_COMMAND to command())
        val recorder = RecordingRunner { request ->
            Files.writeString(outArg(request), """{"schema": 2}""")
            CommandResult(0, "", "warning")
        }

        val result = TransportReportRunner(recorder, fixedTemp(work.resolve("tmp"))).run(pluginDir, commands, work)

        val failure = assertInstanceOf(TransportRunResult.Failed::class.java, result)
        assertTrue(failure.message.contains("invalid report"), failure.message)
        assertTrue(failure.message.contains("schema"), failure.message)
        assertEquals("warning", failure.stderr)
    }

    @Test
    fun `an escaping or missing workdir fails before running anything`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        val recorder = RecordingRunner { CommandResult(0, "", "") }
        val runner = TransportReportRunner(recorder, fixedTemp(work.resolve("tmp")))

        for (workdir in listOf("../outside", "missing-dir")) {
            val result = runner.run(pluginDir, mapOf(TransportReportRunner.DEFAULT_COMMAND to command(workdir)), work)
            val failure = assertInstanceOf(TransportRunResult.Failed::class.java, result)
            assertTrue(failure.message.contains("workdir"), failure.message)
            assertTrue(failure.message.contains(workdir), failure.message)
        }
        assertNull(recorder.captured)
    }
    @Test
    fun `requires a log file when argv uses the log placeholder`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        val command = PluginCommand(
            argv = listOf("report", "--log", "{log}", "--out", "{out}"),
            workdir = ".",
            timeoutMs = 5_000,
            outputs = listOf("transport-report.json")
        )
        val recorder = RecordingRunner { CommandResult(0, "", "") }

        val result = TransportReportRunner(recorder, fixedTemp(work.resolve("tmp")))
            .run(pluginDir, mapOf(TransportReportRunner.DEFAULT_COMMAND to command), work)

        val failure = assertInstanceOf(TransportRunResult.Failed::class.java, result)
        assertTrue(failure.message.contains("log file"), failure.message)
        assertNull(recorder.captured)
    }

    @Test
    fun `renders the selected log path into argv`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        val logFile = Files.writeString(work.resolve("decode.log"), "log line\n")
        val command = PluginCommand(
            argv = listOf("report", "--log", "{log}", "--out", "{out}"),
            workdir = ".",
            timeoutMs = 5_000,
            outputs = listOf("transport-report.json")
        )
        val recorder = RecordingRunner { request ->
            Files.writeString(outArg(request), REPORT_JSON)
            CommandResult(0, "", "")
        }

        val result = TransportReportRunner(recorder, fixedTemp(work.resolve("tmp")))
            .run(pluginDir, mapOf(TransportReportRunner.DEFAULT_COMMAND to command), work, logFile.toRealPath())

        assertInstanceOf(TransportRunResult.Ok::class.java, result)
        val request = recorder.captured!!
        val logIndex = request.argv.indexOf("--log")
        assertEquals(logFile.toRealPath().toString(), request.argv[logIndex + 1])
    }

    @Test
    fun `cleanup runs after both successful and failed runs`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        val commands = mapOf(TransportReportRunner.DEFAULT_COMMAND to command())
        val cleaned = mutableListOf<Path>()
        val trackingTemp = object : TransportTempDirectory {
            override fun create(): Path = TransportTempDirectory.SYSTEM.create()

            override fun cleanup(dir: Path) {
                cleaned.add(dir.toAbsolutePath().normalize())
                TransportTempDirectory.SYSTEM.cleanup(dir)
            }
        }
        val okRunner = TransportReportRunner(
            RecordingRunner { request ->
                Files.writeString(outArg(request), REPORT_JSON)
                CommandResult(0, "", "")
            },
            trackingTemp
        )

        val ok = okRunner.run(pluginDir, commands, work)
        assertInstanceOf(TransportRunResult.Ok::class.java, ok)
        assertEquals(1, cleaned.size)
        assertTrue(!Files.exists(cleaned[0]), "temp dir should be removed: ${cleaned[0]}")

        val failedRunner = TransportReportRunner(
            RecordingRunner { CommandResult(2, "", "failed") },
            trackingTemp
        )
        val failed = failedRunner.run(pluginDir, commands, work)
        assertInstanceOf(TransportRunResult.Failed::class.java, failed)
        assertEquals(2, cleaned.size)
        assertTrue(!Files.exists(cleaned[1]), "temp dir should be removed: ${cleaned[1]}")
        assertTrue(cleaned[0] != cleaned[1], "each run should get its own temp dir")
    }

}
