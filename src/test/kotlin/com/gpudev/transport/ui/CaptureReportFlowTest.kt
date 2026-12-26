/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.ui

import com.gpudev.projectplugin.command.PluginCommandRunner
import com.gpudev.projectplugin.load.CommandRequest
import com.gpudev.projectplugin.load.CommandResult
import com.gpudev.projectplugin.load.CommandRunner
import com.gpudev.projectplugin.manifest.PluginCommand
import com.gpudev.projectplugin.manifest.PluginManifest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

private const val CAPTURE_LOG = "[1798290064836] INFO capture log\n"

private val REPORT_JSON = """
{
  "schema": 1,
  "source": "combined.log",
  "requests": [{ "request": "1", "kv_bytes": 573440 }]
}
""".trimIndent()

class CaptureReportFlowTest {

    private class RecordingRunner(
        private val respond: (String, List<String>) -> CommandResult
    ) : CommandRunner {
        val requests: MutableList<List<String>> = mutableListOf()

        override fun run(request: CommandRequest): CommandResult {
            requests += request.argv
            return respond(request.argv.first(), request.argv.drop(1))
        }
    }

    private fun manifest(commands: Map<String, PluginCommand>): PluginManifest =
        PluginManifest(
            id = "demo",
            name = "Demo",
            apiVersion = 1,
            requiresGpuDev = null,
            provides = listOf("transport"),
            commands = commands,
            kernels = null,
            presets = null,
            transport = "data/transport.json"
        )

    private fun command(vararg argv: String, output: String): PluginCommand =
        PluginCommand(
            argv = argv.toList(),
            workdir = ".",
            timeoutMs = 5_000,
            outputs = listOf(output)
        )

    private fun flow(runner: CommandRunner, work: Path): CaptureReportFlow {
        var serial = 0
        val commandRunner = PluginCommandRunner(runner) {
            Files.createTempDirectory(work, "plugin-run-${serial++}-")
        }
        val reportRunner = TransportReportRunner(runner)
        return CaptureReportFlow(commandRunner, reportRunner)
    }

    @Test
    fun `runs capture then transport-report with the captured output as log`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        val projectPath = Files.createDirectories(work.resolve("project"))
        val runner = RecordingRunner { executable, args ->
            when (executable) {
                "capture" -> {
                    Files.writeString(Path.of(args.last()), CAPTURE_LOG)
                    CommandResult(0, "captured", "")
                }
                "report" -> {
                    Files.writeString(Path.of(args.last()), REPORT_JSON)
                    CommandResult(0, "", "")
                }
                else -> error("unexpected command $executable")
            }
        }
        val manifest = manifest(
            mapOf(
                CaptureReportFlow.CAPTURE_COMMAND to command("capture", "{out}", output = "capture.log"),
                CaptureReportFlow.TRANSPORT_COMMAND to command("report", "{log}", "{out}", output = "report.json")
            )
        )

        val result = flow(runner, work).run(pluginDir, manifest, projectPath)

        val ok = assertInstanceOf(CaptureReportResult.Ok::class.java, result)
        assertEquals(1, ok.report.schema)
        assertEquals("combined.log", ok.report.source)
        assertEquals(573440L, ok.report.requests.single().kvBytes)
        assertEquals(CAPTURE_LOG, Files.readString(ok.logFile))
        assertEquals(listOf("capture", "report"), runner.requests.map { it.first() })
        val reportArgs = runner.requests[1]
        assertEquals(ok.logFile.toAbsolutePath().normalize().toString(), reportArgs[1])
    }

    @Test
    fun `capture without a written output file fails`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        val projectPath = Files.createDirectories(work.resolve("project"))
        val runner = RecordingRunner { executable, _ ->
            check(executable == "capture")
            CommandResult(0, "done", "")
        }
        val manifest = manifest(
            mapOf(
                CaptureReportFlow.CAPTURE_COMMAND to command("capture", "{out}", output = "capture.log"),
                CaptureReportFlow.TRANSPORT_COMMAND to command("report", "{log}", "{out}", output = "report.json")
            )
        )

        val result = flow(runner, work).run(pluginDir, manifest, projectPath)

        val failure = assertInstanceOf(CaptureReportResult.Failed::class.java, result)
        assertTrue(failure.message.contains("no log/output file was produced"), failure.message)
        assertEquals(listOf("capture"), runner.requests.map { it.first() })
    }

    @Test
    fun `failed capture reports the plugin command error`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        val projectPath = Files.createDirectories(work.resolve("project"))
        val runner = RecordingRunner { _, _ -> CommandResult(2, "", "capture broke") }
        val manifest = manifest(
            mapOf(
                CaptureReportFlow.CAPTURE_COMMAND to command("capture", "{out}", output = "capture.log"),
                CaptureReportFlow.TRANSPORT_COMMAND to command("report", "{log}", "{out}", output = "report.json")
            )
        )

        val result = flow(runner, work).run(pluginDir, manifest, projectPath)

        val failure = assertInstanceOf(CaptureReportResult.Failed::class.java, result)
        assertTrue(failure.message.contains("Cannot run capture"), failure.message)
        assertTrue(failure.message.contains("capture broke"), failure.message)
        assertEquals(listOf("capture"), runner.requests.map { it.first() })
    }

    @Test
    fun `missing capture command fails before running anything`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        val projectPath = Files.createDirectories(work.resolve("project"))
        val runner = RecordingRunner { _, _ -> error("nothing should run") }
        val manifest = manifest(
            mapOf(
                CaptureReportFlow.TRANSPORT_COMMAND to command("report", "{log}", "{out}", output = "report.json")
            )
        )

        val result = flow(runner, work).run(pluginDir, manifest, projectPath)

        val failure = assertInstanceOf(CaptureReportResult.Failed::class.java, result)
        assertTrue(failure.message.contains("No 'capture' command declared"), failure.message)
        assertTrue(runner.requests.isEmpty())
    }

    @Test
    fun `report failure after a successful capture names the report stage`(@TempDir work: Path) {
        val pluginDir = Files.createDirectories(work.resolve("plugin"))
        val projectPath = Files.createDirectories(work.resolve("project"))
        val runner = RecordingRunner { executable, args ->
            if (executable == "capture") {
                Files.writeString(Path.of(args.last()), CAPTURE_LOG)
                CommandResult(0, "", "")
            } else {
                CommandResult(1, "", "bad report")
            }
        }
        val manifest = manifest(
            mapOf(
                CaptureReportFlow.CAPTURE_COMMAND to command("capture", "{out}", output = "capture.log"),
                CaptureReportFlow.TRANSPORT_COMMAND to command("report", "{log}", "{out}", output = "report.json")
            )
        )

        val result = flow(runner, work).run(pluginDir, manifest, projectPath)

        val failure = assertInstanceOf(CaptureReportResult.Failed::class.java, result)
        assertTrue(failure.message.contains("transport-report failed"), failure.message)
        assertTrue(failure.message.contains("bad report"), failure.message)
    }
}
