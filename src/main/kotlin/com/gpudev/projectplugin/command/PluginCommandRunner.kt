/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.command

import com.gpudev.projectplugin.load.CommandRequest
import com.gpudev.projectplugin.load.CommandResult
import com.gpudev.projectplugin.load.CommandRunner
import com.gpudev.projectplugin.load.CommandTemplate
import com.gpudev.projectplugin.load.PluginDirectory
import com.gpudev.projectplugin.manifest.PluginCommand
import java.nio.file.Files
import java.nio.file.Path

/** Outcome of one generic plugin command run. Streams are kept verbatim for diagnostics. */
sealed interface PluginCommandRunResult {
    /** Command exited with zero. [outFile] is the scratch path reserved for the declared output. */
    data class Ok(
        val exitCode: Int,
        val stdout: String,
        val stderr: String,
        val outFile: Path?
    ) : PluginCommandRunResult

    /** [message] is short and safe to show in the UI; streams are preserved when available. */
    data class Failed(
        val message: String,
        val stdout: String = "",
        val stderr: String = ""
    ) : PluginCommandRunResult
}

/**
 * Runs any declared plugin command without parsing its output.
 *
 * Pure JVM: no Swing, no IDE services and no shell. The plugin directory is both the `{plugin}`
 * value and the root for the command's workdir; the caller passes the command directly, so no
 * manifest or registry I/O happens here.
 */
class PluginCommandRunner(
    private val runner: CommandRunner,
    private val tempFactory: () -> Path = { Files.createTempDirectory("gpudev-plugin-") }
) {
    /**
     * @param pluginDir attached plugin directory; also used as `{plugin}`.
     * @param commandName manifest key, used only in error messages.
     * @param command parsed command to execute.
     * @param projectPath value for `{project}`.
     * @param logFile optional log file for `{log}`; required when the command uses that placeholder.
     */
    fun run(
        pluginDir: Path,
        commandName: String,
        command: PluginCommand,
        projectPath: Path,
        logFile: Path? = null
    ): PluginCommandRunResult {
        if (command.argv.isEmpty()) {
            return PluginCommandRunResult.Failed("Command '$commandName' has an empty argv")
        }
        val pluginRoot = pluginDir.toAbsolutePath().normalize()
        val workdir = PluginDirectory(pluginRoot).resolve(command.workdir)
            ?.takeIf { Files.isDirectory(it) }
            ?: return PluginCommandRunResult.Failed(
                "Command '$commandName' has an unusable workdir '${command.workdir}' under plugin directory $pluginRoot"
            )
        val logFailure = logMessage(command, commandName, logFile)
        if (logFailure != null) return PluginCommandRunResult.Failed(logFailure)
        val tempDir = createTempDir().getOrElse { failure ->
            return PluginCommandRunResult.Failed(
                "Cannot create a temp directory for '$commandName': ${failure.message ?: failure::class.java.name}"
            )
        }
        val outFile = tempDir.resolve(outputFileName(command))
        val vars = buildVars(pluginRoot, projectPath, tempDir, outFile, logFile)
        val request = CommandRequest(
            argv = CommandTemplate.render(command.argv, vars),
            workdir = workdir,
            timeoutMs = command.timeoutMs
        )
        return execute(commandName, request, outFile)
    }

    /** Returns a user-facing failure when `{log}` is used without a usable log path, otherwise null. */
    private fun logMessage(command: PluginCommand, commandName: String, logFile: Path?): String? {
        if ("log" !in CommandTemplate.placeholders(command.argv) || logFile != null) return null
        return "Command '$commandName' uses {log}; choose a log file first"
    }

    private fun createTempDir(): Result<Path> = runCatching {
        tempFactory().toAbsolutePath().normalize().also { Files.createDirectories(it) }
    }

    private fun buildVars(
        pluginRoot: Path,
        projectPath: Path,
        tempDir: Path,
        outFile: Path,
        logFile: Path?
    ): Map<String, String> = buildMap {
        put("out", outFile.toString())
        put("project", projectPath.toAbsolutePath().normalize().toString())
        put("plugin", pluginRoot.toString())
        put("temp", tempDir.toString())
        if (logFile != null) put("log", logFile.toAbsolutePath().normalize().toString())
    }

    private fun execute(
        commandName: String,
        request: CommandRequest,
        outFile: Path
    ): PluginCommandRunResult {
        val result = try {
            runner.run(request)
        } catch (failure: Exception) {
            return PluginCommandRunResult.Failed(
                "Command '$commandName' could not be run: " +
                    redactSecrets(failure.message ?: failure::class.java.name)
            )
        }
        if (result.exitCode != 0) {
            return PluginCommandRunResult.Failed(
                exitMessage(commandName, result),
                result.stdout,
                result.stderr
            )
        }
        return PluginCommandRunResult.Ok(result.exitCode, result.stdout, result.stderr, outFile)
    }

    /** Uses only the file name of a declared output, so a manifest cannot direct writes outside temp. */
    private fun outputFileName(command: PluginCommand): String {
        val declared = command.outputs.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_OUTPUT
        val name = runCatching { Path.of(declared).fileName?.toString() }.getOrNull()
        return name?.takeIf { it.isNotBlank() && it != "." && it != ".." } ?: DEFAULT_OUTPUT
    }

    private fun exitMessage(name: String, result: CommandResult): String =
        "Command '$name' failed with exit ${result.exitCode}; " +
            "stdout: ${summary(result.stdout)}; stderr: ${summary(result.stderr)}"

    private fun summary(text: String): String {
        val flat = redactSecrets(text).trim().replace(WHITESPACE, " ")
        if (flat.isEmpty()) return "<empty>"
        return if (flat.length > SUMMARY_LIMIT) "..." + flat.takeLast(SUMMARY_LIMIT) else flat
    }

    /**
     * Masks secret-looking `NAME=VALUE` assignments in free-form output before it enters a summary.
     * Full streams stay untouched in [PluginCommandRunResult.Failed] for diagnostics.
     */
    private fun redactSecrets(text: String): String = SECRET_ASSIGNMENT.replace(text) { match ->
        val name = match.groupValues[1]
        if (isSecretName(name)) "$name=$MASK" else match.value
    }

    private fun isSecretName(name: String): Boolean {
        val words = name.lowercase().split(Regex("[^a-z0-9]+")).filter(String::isNotEmpty)
        return words.any { it in SECRET_WORDS } || words.lastOrNull() == "key"
    }

    companion object {
        const val DEFAULT_OUTPUT: String = "output.json"
        private const val SUMMARY_LIMIT: Int = 200
        private const val MASK: String = "***"
        private val WHITESPACE = Regex("\\s+")
        private val SECRET_WORDS = setOf("token", "password", "passwd", "secret", "credential", "apikey")
        private val SECRET_ASSIGNMENT = Regex(
            """(?<![A-Za-z0-9_])([A-Za-z_][A-Za-z0-9_]*)=("[^"]*"|'[^']*'|\S+)"""
        )
    }
}
