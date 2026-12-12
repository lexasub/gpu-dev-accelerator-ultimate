/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.ssh

import com.gpudev.toolchain.settings.ToolchainRemoteSettings
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.openapi.diagnostic.Logger
import com.gpudev.toolchain.exec.CommandOrigin
import com.gpudev.toolchain.exec.CommandRedaction
import com.gpudev.toolchain.exec.EnvironmentVariables
import com.gpudev.toolchain.exec.ExecutedCommandLine
import com.gpudev.toolchain.exec.PathMapper
import com.gpudev.toolchain.exec.RemoteToolTransport
import com.gpudev.toolchain.exec.TempArtifactPolicy
import com.gpudev.toolchain.exec.ToolResult

/**
 * Remote transport for the plugin-owned SSH backend over a shared filesystem.
 *
 * The plugin does not deploy or synchronize anything here: the project is expected to be mounted
 * on both machines (NFS/SMB/...), so [needsTransfer] is always false and transfers fail loudly.
 * Authentication is expected to be non-interactive (agent or key) because `ssh` runs in BatchMode.
 *
 * Note: the IntelliJ Platform SSH API (`com.intellij.ssh.*`) is not part of the compile classpath
 * of the oldest supported platform (IC 2023.2), so this transport drives the system OpenSSH client
 * instead. That keeps the plugin compatible with `sinceBuild=232` and needs no extra dependency.
 */
internal class PluginSshSharedFsTransport(
    private val remote: ToolchainRemoteSettings,
    private val mapper: PathMapper,
    private val sshExecutable: String = DEFAULT_SSH_EXECUTABLE
) : RemoteToolTransport {

    /** The mount makes remote artifacts locally readable, so nothing is copied either way. */
    override val tempArtifactPolicy: TempArtifactPolicy = TempArtifactPolicy.SHARED

    override fun resolve(configuredPath: String, vararg names: String): String? {
        if (configuredPath.isNotBlank()) return configuredPath
        for (name in names) {
            val result = run(listOf("command", "-v", name), null, RESOLVE_TIMEOUT_MS)
            val path = result.stdout.lineSequence().firstOrNull()?.trim()
            if (result.success && !path.isNullOrBlank()) return path
        }
        LOG.warn("Plugin SSH resolve: none of [${names.joinToString()}] found on '${remote.host}'")
        return null
    }

    override fun run(
        command: List<String>,
        workDirectory: String?,
        timeoutMs: Int,
        environment: List<String>
    ): ToolResult {
        if (remote.host.isBlank()) {
            return ToolResult(-1, "", "Plugin SSH toolchain has no host configured", false)
        }
        return try {
            val remoteCommand = SshCommandLine.remoteCommand(
                command,
                SshCommandLine.workDirectory(workDirectory, remote.target),
                environment
            )
            val args = SshCommandLine.connectionArgs(remote, sshExecutable) + remoteCommand
            val commandLine = GeneralCommandLine(args).withCharset(Charsets.UTF_8)
            val output = CapturingProcessHandler(commandLine).runProcess(timeoutMs)
            ToolResult(
                output.exitCode,
                output.stdout,
                output.stderr,
                output.isTimeout,
                describe(command, workDirectory, environment)
            )
        } catch (e: Exception) {
            ToolResult(-1, "", e.message ?: "Failed to start $sshExecutable", false)
        }
    }

    /** The local `ssh ...` line exactly as [run] built it, safe to copy into a shell. */
    override fun describe(
        command: List<String>,
        workDirectory: String?,
        environment: List<String>
    ): ExecutedCommandLine? {
        if (command.isEmpty()) return null
        return runCatching {
            val remoteDirectory = SshCommandLine.workDirectory(workDirectory, remote.target)
            val remoteCommand = SshCommandLine.remoteCommand(
                CommandRedaction.redactAll(command),
                remoteDirectory,
                environment
            )
            val args = SshCommandLine.connectionArgs(remote, sshExecutable) + remoteCommand
            ExecutedCommandLine(
                text = SshCommandLine.line(args),
                origin = CommandOrigin.PLUGIN_SSH,
                workDir = remoteDirectory?.let(CommandRedaction::redactArgument)
            )
        }.getOrNull()
    }

    override fun toRemotePath(localPath: String): String =
        mapper.toRemote(localPath) ?: error(
            "No shared-filesystem path mapping from '$localPath' to '${remote.host}'; " +
                "check the toolchain path mapping settings"
        )

    override fun toLocalPath(remotePath: String): String? = mapper.toLocal(remotePath)

    /**
     * Creates the temporary artifact inside the mapped remote tree, so [toLocalPath] resolves it
     * too. This keeps [TempArtifactPolicy.SHARED] coherent for callers that still ask for a temp
     * file directly; the execution adapter maps caller-owned artifacts instead.
     */
    override fun createTemporaryFile(): String {
        val directory = sharedTempDirectory()
        val mkdir = run(listOf("mkdir", "-p", directory), null, SHORT_TIMEOUT_MS, emptyList())
        if (!mkdir.success) {
            error("Plugin SSH could not create '$directory': ${mkdir.combined.ifBlank { "ssh failed" }}")
        }
        val result = run(
            listOf("mktemp", "$directory/gpudev-XXXXXX"),
            null,
            SHORT_TIMEOUT_MS,
            emptyList()
        )
        val path = result.stdout.lineSequence().firstOrNull()?.trim()
        if (!result.success || path.isNullOrBlank()) {
            error("Plugin SSH could not create a remote temporary file: ${result.combined.ifBlank { "ssh failed" }}")
        }
        return path
    }

    private fun sharedTempDirectory(): String {
        val root = mapper.remoteRoot()?.takeIf { it.isNotBlank() }
            ?: remote.target.trim().takeIf { it.isNotBlank() }
            ?: "/tmp"
        return root.trimEnd('/') + "/.gpudev/tmp"
    }

    override fun needsTransfer(localPath: String, remotePath: String): Boolean = false

    override fun upload(localPath: String, remotePath: String) {
        error(
            "Shared-filesystem SSH toolchain does not upload files; " +
                "mount the project on the remote host instead of enabling plugin-managed transfers"
        )
    }

    override fun download(remotePath: String, localPath: String) {
        error(
            "Shared-filesystem SSH toolchain does not download files; " +
                "mount the project on the remote host instead of enabling plugin-managed transfers"
        )
    }

    override fun delete(remotePath: String, timeoutMs: Int) {
        run(listOf("rm", "-f", remotePath), null, timeoutMs, emptyList())
    }

    private companion object {
        private val LOG = Logger.getInstance(PluginSshSharedFsTransport::class.java)
        private const val DEFAULT_SSH_EXECUTABLE = "ssh"
        private const val RESOLVE_TIMEOUT_MS = 15_000
        private const val SHORT_TIMEOUT_MS = 15_000
    }
}

/**
 * Builds the local `ssh` command line. Pure functions so quoting and argument ordering can be
 * tested without a server.
 */
internal object SshCommandLine {

    private val SAFE_ARGUMENT = Regex("[A-Za-z0-9_@%+=:,./-]+")

    /** Options and destination; the caller appends the remote command as one final argument. */
    fun connectionArgs(remote: ToolchainRemoteSettings, sshExecutable: String): List<String> = buildList {
        require(remote.port in 1..65535) { "Invalid SSH port: ${remote.port}" }
        add(sshExecutable)
        add("-o")
        add("BatchMode=yes")
        add("-o")
        add("ConnectTimeout=${remote.connectTimeoutSeconds.coerceAtLeast(1)}")
        add("-p")
        add(remote.port.toString())
        if (remote.identityFile.isNotBlank()) {
            add("-i")
            add(remote.identityFile)
        }
        addAll(splitOptions(remote.extraSshOptions))
        add(if (remote.user.isBlank()) remote.host else "${remote.user}@${remote.host}")
    }

    /**
     * Joins argv with POSIX quoting and prefixes a `cd` when a working directory is set.
     *
     * Environment assignments are placed on the executed command itself (`cd ... && KEY=value
     * exec ...` for a remote command). Prefixing the `cd` would only affect that builtin, not the
     * tool process, so the env prefix must stay attached to the final command.
     */
    fun remoteCommand(
        command: List<String>,
        workDirectory: String?,
        environment: List<String> = emptyList()
    ): String {
        require(command.isNotEmpty()) { "Command must not be empty" }
        val joined = command.joinToString(" ") { quote(it) }
        val assignments = EnvironmentVariables.assignments(environment, ::quote)
        val withEnvironment = if (assignments.isEmpty()) joined else "$assignments $joined"
        if (workDirectory.isNullOrBlank()) return withEnvironment
        val prefix = if (assignments.isEmpty()) "" else "$assignments "
        return "cd ${quote(workDirectory)} && ${prefix}exec $joined"
    }

    /**
     * Working directory for one command: an explicitly resolved directory wins; otherwise the
     * profile's remote working root ([ToolchainRemoteSettings.target]) applies. A blank target or a
     * blank explicit directory yields `null`, which keeps the previous "no `cd`" behaviour.
     */
    fun workDirectory(workDirectory: String?, target: String): String? =
        workDirectory?.takeIf(String::isNotBlank) ?: target.trim().takeIf(String::isNotBlank)

    /** Single-quotes an argument unless it only contains characters that are safe in a shell. */
    fun quote(argument: String): String {
        if (argument.isNotEmpty() && SAFE_ARGUMENT.matches(argument)) return argument
        return "'" + argument.replace("'", "'\\''") + "'"
    }

    /** Renders a local argv for a POSIX shell; the final argument (remote command) is quoted as one. */
    fun line(argv: List<String>): String {
        require(argv.isNotEmpty()) { "Command must not be empty" }
        return argv.joinToString(" ") { quote(it) }
    }

    /** Splits user-supplied ssh options, honoring single and double quotes. */
    fun splitOptions(options: String): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var tokenStarted = false
        for (character in options) {
            when {
                quote != null && character == quote -> quote = null
                quote != null -> current.append(character)
                character == '\'' || character == '"' -> {
                    quote = character
                    tokenStarted = true
                }
                character.isWhitespace() -> {
                    if (tokenStarted) {
                        result.add(current.toString())
                        current.clear()
                        tokenStarted = false
                    }
                }
                else -> {
                    current.append(character)
                    tokenStarted = true
                }
            }
        }
        require(quote == null) { "Unbalanced quote in extra SSH options: $options" }
        if (tokenStarted) result.add(current.toString())
        return result
    }
}
