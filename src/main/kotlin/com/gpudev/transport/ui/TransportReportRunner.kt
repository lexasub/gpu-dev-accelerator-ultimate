/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.ui

import com.gpudev.projectplugin.load.CommandRequest
import com.gpudev.projectplugin.load.CommandResult
import com.gpudev.projectplugin.load.CommandRunner
import com.gpudev.projectplugin.load.CommandTemplate
import com.gpudev.projectplugin.load.PluginDirectory
import com.gpudev.projectplugin.manifest.PluginCommand
import com.gpudev.transport.model.TransportParseResult
import com.gpudev.transport.model.TransportReport
import com.gpudev.transport.model.TransportReportParser
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/** Outcome of one plugin `transport-report` run. Streams are kept verbatim for diagnostics. */
sealed interface TransportRunResult {
    data class Ok(val report: TransportReport, val stdout: String, val stderr: String) : TransportRunResult

    /** [message] is short and safe to show in the UI; no host paths beyond the plugin/temp dirs. */
    data class Failed(val message: String, val stdout: String = "", val stderr: String = "") : TransportRunResult
}

/**
 * Supplies the scratch directory for one report run. The runner creates the returned directory if
 * needed and asks the strategy to [cleanup] it after the run; the default cleanup is a no-op, so
 * injected test directories survive.
 */
fun interface TransportTempDirectory {
    fun create(): Path

    /** Releases a directory previously returned by [create]; failures are ignored. */
    fun cleanup(dir: Path) {}

    companion object {
        val SYSTEM: TransportTempDirectory = object : TransportTempDirectory {
            override fun create(): Path = Files.createTempDirectory("gpudev-transport-")

            override fun cleanup(dir: Path) {
                runCatching {
                    Files.walk(dir).use { paths ->
                        paths.sorted(Comparator.reverseOrder<Path>()).forEach { Files.deleteIfExists(it) }
                    }
                }
            }
        }
    }
}

/**
 * Runs a declared plugin command and parses the report it writes.
 *
 * Pure JVM: no Swing, no [com.intellij.openapi.project.Project] services and no shell. The plugin
 * directory is the `{plugin}` value and the root for the command's workdir; the caller passes the
 * manifest commands, so no manifest I/O happens here.
 */
class TransportReportRunner(
    private val runner: CommandRunner,
    private val tempDirectory: TransportTempDirectory = TransportTempDirectory.SYSTEM
) {
    /**
     * @param pluginDir attached plugin directory; also used as `{plugin}`.
     * @param commands `PluginManifest.commands` from the loaded status.
     * @param projectPath value for `{project}`.
     * @param logFile selected transport log for `{log}`; required when the command uses it.
     * @param commandName manifest key to execute.
     */
    fun run(
        pluginDir: Path,
        commands: Map<String, PluginCommand>,
        projectPath: Path,
        logFile: Path? = null,
        commandName: String = DEFAULT_COMMAND
    ): TransportRunResult {
        val command = commands[commandName]
            ?: return TransportRunResult.Failed(missingCommandMessage(commandName, commands))
        val plan = when (val prepared = planRun(command, commandName, pluginDir, logFile)) {
            is RunPlan.Rejected -> return TransportRunResult.Failed(prepared.message)
            is RunPlan.Ready -> prepared
        }
        val outFile = plan.tempDir.resolve(outputFileName(command))
        val vars = mapOf(
            "log" to plan.logValue,
            "out" to outFile.toString(),
            "project" to projectPath.toAbsolutePath().normalize().toString(),
            "plugin" to plan.pluginRoot.toString(),
            "temp" to plan.tempDir.toString()
        )
        val request = CommandRequest(
            argv = CommandTemplate.render(command.argv, vars),
            workdir = plan.workdir,
            timeoutMs = command.timeoutMs
        )
        return try {
            runAndRead(commandName, request, outFile)
        } finally {
            tempDirectory.cleanup(plan.tempDir)
        }
    }

    private sealed interface RunPlan {
        data class Ready(val logValue: String, val workdir: Path, val pluginRoot: Path, val tempDir: Path) : RunPlan
        data class Rejected(val message: String) : RunPlan
    }

    /** Resolves argv requirements, workdir and scratch directory before anything is executed. */
    private fun planRun(
        command: PluginCommand,
        commandName: String,
        pluginDir: Path,
        logFile: Path?
    ): RunPlan {
        if (command.argv.isEmpty()) {
            return RunPlan.Rejected("Command '$commandName' has an empty argv")
        }
        val logValue = when (val checked = resolveLog(command, commandName, logFile)) {
            is TransportLogInput.Result.Ok -> checked.path.toString()
            is TransportLogInput.Result.Failed -> return RunPlan.Rejected(checked.message)
        }
        val pluginRoot = pluginDir.toAbsolutePath().normalize()
        val workdir = PluginDirectory(pluginRoot).resolve(command.workdir)
            ?: return RunPlan.Rejected(workdirMessage(commandName, command, pluginRoot))
        val tempDir = try {
            val created = tempDirectory.create().toAbsolutePath().normalize()
            Files.createDirectories(created)
            created
        } catch (failure: Exception) {
            return RunPlan.Rejected(
                "Cannot create a temp directory for '$commandName': ${failure.message ?: failure::class.java.name}"
            )
        }
        return RunPlan.Ready(logValue, workdir, pluginRoot, tempDir)
    }

    /** Returns the normalized `{log}` value, or a user-facing message when it cannot be used. */
    private fun resolveLog(
        command: PluginCommand,
        commandName: String,
        logFile: Path?
    ): TransportLogInput.Result {
        if ("log" !in CommandTemplate.placeholders(command.argv)) {
            return TransportLogInput.Result.Ok(logFile?.toAbsolutePath()?.normalize() ?: Path.of(""))
        }
        if (logFile == null) {
            return TransportLogInput.Result.Failed(
                "Command '$commandName' reads a log file; choose one with Log file… first"
            )
        }
        return when (val checked = TransportLogInput.check(logFile)) {
            is TransportLogInput.Result.Ok -> checked
            is TransportLogInput.Result.Failed ->
                TransportLogInput.Result.Failed("Command '$commandName' has no usable log: ${checked.message}")
        }
    }

    private fun runAndRead(commandName: String, request: CommandRequest, outFile: Path): TransportRunResult {
        val result = try {
            runner.run(request)
        } catch (failure: Exception) {
            return TransportRunResult.Failed(
                "Command '$commandName' could not be run: ${failure.message ?: failure::class.java.name}"
            )
        }
        if (result.exitCode != 0) {
            return TransportRunResult.Failed(exitMessage(commandName, result), result.stdout, result.stderr)
        }
        return readReport(commandName, outFile, result)
    }

    private fun readReport(commandName: String, outFile: Path, result: CommandResult): TransportRunResult {
        val text = try {
            if (!Files.isRegularFile(outFile)) {
                return TransportRunResult.Failed(
                    "Command '$commandName' output $outFile was not created",
                    result.stdout,
                    result.stderr
                )
            }
            val bytes = Files.newInputStream(outFile).use { input ->
                input.readNBytes((MAX_REPORT_BYTES + 1).toInt())
            }
            if (bytes.size.toLong() > MAX_REPORT_BYTES) {
                return TransportRunResult.Failed(
                    "Command '$commandName' output $outFile is too large to read safely",
                    result.stdout,
                    result.stderr
                )
            }
            String(bytes, Charsets.UTF_8)
        } catch (failure: Exception) {
            return TransportRunResult.Failed(
                "Command '$commandName' output $outFile cannot be read: ${failure.message ?: failure::class.java.name}",
                result.stdout,
                result.stderr
            )
        }
        return when (val parsed = TransportReportParser.parse(text)) {
            is TransportParseResult.Ok -> TransportRunResult.Ok(parsed.report, result.stdout, result.stderr)
            is TransportParseResult.Failed -> TransportRunResult.Failed(
                "Command '$commandName' wrote an invalid report to $outFile: ${parsed.message}",
                result.stdout,
                result.stderr
            )
        }
    }

    /** Uses only the file name of a declared output, so a manifest cannot direct writes outside temp. */
    private fun outputFileName(command: PluginCommand): String {
        val declared = command.outputs.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_OUTPUT
        val name = runCatching { Path.of(declared).fileName?.toString() }.getOrNull()
        return name?.takeIf { it.isNotBlank() && it != "." && it != ".." } ?: DEFAULT_OUTPUT
    }

    private fun missingCommandMessage(name: String, commands: Map<String, PluginCommand>): String {
        val available = commands.keys.sorted().joinToString(", ")
        return if (available.isEmpty()) {
            "Plugin does not declare command '$name' (no commands declared)"
        } else {
            "Plugin does not declare command '$name' (available: $available)"
        }
    }

    private fun workdirMessage(name: String, command: PluginCommand, pluginRoot: Path): String =
        "Command '$name' has an unusable workdir '${command.workdir}' under plugin directory $pluginRoot"

    private fun exitMessage(name: String, result: CommandResult): String =
        "Command '$name' failed with exit ${result.exitCode}; " +
            "stdout: ${summary(result.stdout)}; stderr: ${summary(result.stderr)}"

    private fun summary(text: String): String {
        val flat = text.trim().replace(WHITESPACE, " ")
        if (flat.isEmpty()) return "<empty>"
        return if (flat.length > SUMMARY_LIMIT) flat.take(SUMMARY_LIMIT) + "..." else flat
    }

    companion object {
        const val DEFAULT_COMMAND: String = "transport-report"
        private const val DEFAULT_OUTPUT: String = "transport-report.json"
        private const val SUMMARY_LIMIT: Int = 200
        private const val MAX_REPORT_BYTES: Long = 4L * 1024L * 1024L
        private val WHITESPACE = Regex("\\s+")
    }
}
