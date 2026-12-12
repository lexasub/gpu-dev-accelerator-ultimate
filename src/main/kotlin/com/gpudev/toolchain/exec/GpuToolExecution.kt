/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.configurations.PathEnvironmentVariableUtil
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.gpudev.toolchain.settings.GpuDevSettings
import com.gpudev.toolchain.settings.ToolchainKind
import java.io.File
import java.lang.reflect.InvocationTargetException
import com.gpudev.toolchain.ResolvedToolchain
import com.gpudev.toolchain.ToolchainResolver
import com.gpudev.toolchain.nvcc.CudaKnownLocations
import com.gpudev.toolchain.nvcc.ResolvedTool
import com.gpudev.toolchain.nvcc.ToolSource
import com.gpudev.toolchain.ssh.ClionRemoteToolchain
import com.gpudev.toolchain.ssh.PluginSshSharedFsTransport

/**
 * Output of one command of a [ToolInvocation]. A single-command invocation produces one step; the
 * SASS flow (nvcc cubin, then nvdisasm) produces two, so nothing that an earlier command printed —
 * `ptxas -Xptxas=-v` resource usage, for example — is lost behind the last command's output.
 *
 * [command] is the argv as it was handed to the adapter, after artifact path mapping, so callers
 * can tell which tool produced this output.
 */
data class ToolStepOutput(
    val command: List<String>,
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean,
    val executedCommand: ExecutedCommandLine? = null
) {
    val combined: String get() = combineOutput(stdout, stderr)
    val success: Boolean get() = exitCode == 0 && !timedOut
}

/**
 * [executedCommand] is the exact line that ran, rendered for the machine that ran it (see
 * [ExecutedCommandLine]). It is `null` when no process was started, for example on a staging or
 * transport failure, because then no command line exists to copy honestly.
 *
 * The top-level fields mirror the **last** step, so single-command consumers that predate
 * [steps] keep reading `stdout`/`stderr`/`exitCode` unchanged. Adapters build results with
 * [fromSteps]; results constructed by hand simply have no [steps] and are treated as one
 * anonymous command by consumers that need per-step detail.
 */
data class ToolResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean,
    val executedCommand: ExecutedCommandLine? = null,
    /** Per-command output in execution order; empty for hand-built results and legacy transports. */
    val steps: List<ToolStepOutput> = emptyList()
) {
    val combined: String get() = combineOutput(stdout, stderr)
    val success: Boolean get() = exitCode == 0 && !timedOut

    companion object {
        /** Wraps [steps] into a result whose top-level fields report the last step. */
        internal fun fromSteps(steps: List<ToolStepOutput>): ToolResult {
            val last = steps.lastOrNull() ?: return ToolResult(-1, "", "No command was provided", false)
            return ToolResult(
                exitCode = last.exitCode,
                stdout = last.stdout,
                stderr = last.stderr,
                timedOut = last.timedOut,
                executedCommand = last.executedCommand,
                steps = steps
            )
        }
    }
}

private fun combineOutput(stdout: String, stderr: String): String = buildString {
    if (stdout.isNotBlank()) append(stdout)
    if (stderr.isNotBlank()) {
        if (isNotEmpty()) append('\n')
        append(stderr)
    }
}

internal enum class ToolArtifactKind { INPUT, OUTPUT, TEMPORARY_OUTPUT, INTERMEDIATE_OUTPUT, PATH_REFERENCE }

internal data class ToolArtifact(val file: File, val kind: ToolArtifactKind)

/**
 * Where a transport keeps temporary and intermediate artifacts.
 *
 * [TRANSFER] is the historical behaviour: the transport allocates a remote temp file, downloads
 * temporary outputs, and removes everything afterwards. [SHARED] means the remote tool writes
 * into a shared mount, so the artifact path is mapped instead of transferred and no download is
 * performed. Transports that do not opt in keep [TRANSFER].
 */
internal enum class TempArtifactPolicy { TRANSFER, SHARED }

/**
 * Paths in [commands] must match declared [artifacts] exactly. Remote transfers for project files
 * are opt-in; temporary outputs are retrieved and removed, while intermediates are cleanup-only.
 */
internal data class ToolInvocation(
    val command: List<String>,
    val workDir: File? = null,
    val artifacts: List<ToolArtifact> = emptyList(),
    val followUpCommands: List<List<String>> = emptyList(),
    /** Ordered `KEY=value` entries; [GpuToolchain] merges in the active profile's environment. */
    val environment: List<String> = emptyList()
) {
    val commands: List<List<String>> get() = listOf(command) + followUpCommands
}

/** Resolves tools and executes invocations for one machine and filesystem. */
internal interface ToolExecutionAdapter {
    fun resolve(configuredPath: String, vararg names: String): String?

    /**
     * Resolution with provenance. [configuredSource] labels a hit on [configuredPath]; PATH and
     * well-known-location hits are labelled by the implementation wherever they are found.
     */
    fun resolveTool(
        configuredPath: String,
        configuredSource: ToolSource,
        vararg names: String
    ): ResolvedTool? =
        resolve(configuredPath, *names)?.let {
            ResolvedTool(it, if (configuredPath.isNotBlank()) configuredSource else ToolSource.PATH)
        }

    fun execute(invocation: ToolInvocation, timeoutMs: Int, transferFiles: Boolean): ToolResult
    fun localPath(toolchainPath: String): String?
}

internal interface RemoteToolTransport {
    /** Default keeps every existing transport on the historical transfer path. */
    val tempArtifactPolicy: TempArtifactPolicy get() = TempArtifactPolicy.TRANSFER

    fun resolve(configuredPath: String, vararg names: String): String?

    /**
     * Default remote chain: configured/derived path (trusted, as before) -> PATH -> one shell probe
     * of the well-known CUDA locations. Implementations that resolve differently can override.
     */
    fun resolveTool(
        configuredPath: String,
        configuredSource: ToolSource,
        vararg names: String
    ): ResolvedTool? {
        if (configuredPath.isNotBlank()) {
            return resolve(configuredPath, *names)?.let { ResolvedTool(it, configuredSource) }
        }
        resolve("", *names)?.let { return ResolvedTool(it, ToolSource.PATH) }
        val known = CudaKnownLocations.probeRemotely(names.toList()) { command ->
            run(command, null, CudaKnownLocations.PROBE_TIMEOUT_MS, emptyList())
        } ?: return null
        return ResolvedTool(known, ToolSource.KNOWN_LOCATION)
    }

    fun run(
        command: List<String>,
        workDirectory: String?,
        timeoutMs: Int,
        environment: List<String> = emptyList()
    ): ToolResult
    fun toRemotePath(localPath: String): String
    fun toLocalPath(remotePath: String): String?
    fun createTemporaryFile(): String
    fun needsTransfer(localPath: String, remotePath: String): Boolean
    fun upload(localPath: String, remotePath: String)
    fun download(remotePath: String, localPath: String)
    fun delete(remotePath: String, timeoutMs: Int)

    /**
     * The exact command line for one [run], rendered for the machine that executes it. Transports
     * that cannot state it truthfully keep the `null` default instead of inventing a line.
     */
    fun describe(
        command: List<String>,
        workDirectory: String?,
        environment: List<String> = emptyList()
    ): ExecutedCommandLine? = null
}

internal class RemoteToolExecutionAdapter(private val transport: RemoteToolTransport) : ToolExecutionAdapter {
    override fun resolve(configuredPath: String, vararg names: String): String? =
        transport.resolve(configuredPath, *names)

    override fun resolveTool(
        configuredPath: String,
        configuredSource: ToolSource,
        vararg names: String
    ): ResolvedTool? = transport.resolveTool(configuredPath, configuredSource, *names)

    override fun execute(invocation: ToolInvocation, timeoutMs: Int, transferFiles: Boolean): ToolResult {
        val staged = try {
            stage(invocation, timeoutMs)
        } catch (e: Exception) {
            return failure(e)
        }
        return try {
            uploadInputs(invocation, staged.paths, transferFiles)
            val commands = invocation.commands.map { command -> command.map { staged.paths[it] ?: it } }
            val workDirectory = invocation.workDir?.let { transport.toRemotePath(it.absolutePath) }
            val steps = mutableListOf<ToolStepOutput>()
            for (command in commands) {
                val step = transport.run(command, workDirectory, timeoutMs, invocation.environment)
                steps += ToolStepOutput(
                    command = command,
                    exitCode = step.exitCode,
                    stdout = step.stdout,
                    stderr = step.stderr,
                    timedOut = step.timedOut,
                    executedCommand = step.executedCommand
                )
                if (!step.success) break
            }
            val finalResult = ToolResult.fromSteps(steps)
            if (finalResult.success) retrieveOutputs(invocation, staged.paths, transferFiles)
            finalResult
        } catch (e: Exception) {
            failure(e)
        } finally {
            cleanup(staged.temporaryPaths, timeoutMs)
        }
    }

    override fun localPath(toolchainPath: String): String? = transport.toLocalPath(toolchainPath)

    private fun stage(invocation: ToolInvocation, timeoutMs: Int): StagedArtifacts {
        val paths = mutableMapOf<String, String>()
        val cleanupPaths = mutableListOf<String>()
        val shared = transport.tempArtifactPolicy == TempArtifactPolicy.SHARED
        try {
            invocation.artifacts.forEach { artifact ->
                val localPath = artifact.file.absolutePath
                val remotePath = stagedRemotePath(artifact, localPath, shared)
                paths[artifact.file.path] = remotePath
                paths[localPath] = remotePath
                if (shouldClean(artifact, shared)) cleanupPaths.add(remotePath)
            }
            return StagedArtifacts(paths, cleanupPaths)
        } catch (e: Exception) {
            cleanup(cleanupPaths, timeoutMs)
            throw e
        }
    }

    private fun stagedRemotePath(artifact: ToolArtifact, localPath: String, shared: Boolean): String =
        when {
            !isTemporary(artifact) -> transport.toRemotePath(localPath)
            shared -> transport.toRemotePath(localPath)
            else -> transport.createTemporaryFile()
        }

    /**
     * A shared TEMPORARY_OUTPUT is the caller's own artifact: the producer reads it after
     * execute() returns and deletes it itself, which also removes it remotely through the mount.
     * Intermediate artifacts are consumed inside execute(), so the adapter always removes them.
     */
    private fun shouldClean(artifact: ToolArtifact, shared: Boolean): Boolean =
        isTemporary(artifact) && (!shared || artifact.kind == ToolArtifactKind.INTERMEDIATE_OUTPUT)

    private fun isTemporary(artifact: ToolArtifact): Boolean =
        artifact.kind == ToolArtifactKind.TEMPORARY_OUTPUT ||
            artifact.kind == ToolArtifactKind.INTERMEDIATE_OUTPUT

    private fun uploadInputs(invocation: ToolInvocation, paths: Map<String, String>, transferFiles: Boolean) {
        invocation.artifacts.filter { it.kind == ToolArtifactKind.INPUT }.forEach { artifact ->
            val remotePath = paths.getValue(artifact.file.path)
            if (transferFiles && transport.needsTransfer(artifact.file.absolutePath, remotePath)) {
                transport.upload(artifact.file.absolutePath, remotePath)
            }
        }
    }

    private fun retrieveOutputs(invocation: ToolInvocation, paths: Map<String, String>, transferFiles: Boolean) {
        val shared = transport.tempArtifactPolicy == TempArtifactPolicy.SHARED
        invocation.artifacts
            .filter { it.kind == ToolArtifactKind.OUTPUT || it.kind == ToolArtifactKind.TEMPORARY_OUTPUT }
            .forEach { artifact ->
                val remotePath = paths.getValue(artifact.file.path)
                val temporary = artifact.kind == ToolArtifactKind.TEMPORARY_OUTPUT
                // Shared temporary outputs are already visible at their local path through the
                // mount, so downloading them would be both unnecessary and forbidden.
                if (temporary && !shared) {
                    transport.download(remotePath, artifact.file.absolutePath)
                } else if (!temporary && transferFiles &&
                    transport.needsTransfer(artifact.file.absolutePath, remotePath)
                ) {
                    transport.download(remotePath, artifact.file.absolutePath)
                }
            }
    }

    private fun cleanup(paths: List<String>, timeoutMs: Int) {
        paths.forEach { path -> runCatching { transport.delete(path, timeoutMs) } }
    }

    private fun failure(error: Exception): ToolResult =
        ToolResult(-1, "", error.rootCause().message ?: "Remote command failed", false)

    private fun Throwable.rootCause(): Throwable {
        if (this !is InvocationTargetException) return this
        return targetException?.rootCause() ?: this
    }

    private data class StagedArtifacts(val paths: Map<String, String>, val temporaryPaths: List<String>)
}

internal class ToolExecutionRouter(
    internal val localAdapter: ToolExecutionAdapter = LocalToolExecutionAdapter(),
    private val clionAdapterForProject: (Project) -> ToolExecutionAdapter? = { ClionRemoteToolchain.current(it) },
    private val stateProvider: () -> GpuDevSettings.State = { GpuDevSettings.getInstance().state }
) {
    fun adapter(
        project: Project,
        resolved: ResolvedToolchain = ToolchainResolver.resolve(stateProvider(), project)
    ): ToolExecutionAdapter = when (resolved.profile.kind) {
        ToolchainKind.LOCAL -> localAdapter
        ToolchainKind.CLION_SSH_DEFAULT -> clionAdapterForProject(project) ?: localAdapter
        ToolchainKind.PLUGIN_SSH_SHARED_FS -> pluginSshAdapter(resolved)
    }

    private fun pluginSshAdapter(resolved: ResolvedToolchain): ToolExecutionAdapter {
        if (resolved.profile.remote.host.isBlank()) {
            LOG.warn("Plugin SSH toolchain '${resolved.profile.name}' has no host; using local execution")
            return localAdapter
        }
        return RemoteToolExecutionAdapter(
            PluginSshSharedFsTransport(resolved.profile.remote, resolved.mapper)
        )
    }

    private companion object {
        private val LOG = Logger.getInstance(ToolExecutionRouter::class.java)
    }
}

internal class LocalToolExecutionAdapter(private val shell: CommandShell = HostShell.current) : ToolExecutionAdapter {
    override fun resolve(configuredPath: String, vararg names: String): String? =
        resolveTool(configuredPath, ToolSource.CONFIGURED, *names)?.path

    override fun resolveTool(
        configuredPath: String,
        configuredSource: ToolSource,
        vararg names: String
    ): ResolvedTool? {
        if (configuredPath.isNotBlank()) {
            val file = File(configuredPath)
            if (file.canExecute()) return ResolvedTool(file.absolutePath, configuredSource)
        }
        for (name in names) {
            val found = PathEnvironmentVariableUtil.findInPath(name)
            if (found != null) return ResolvedTool(found.absolutePath, ToolSource.PATH)
        }
        return CudaKnownLocations.resolveLocally(names.toList())
            ?.let { ResolvedTool(it, ToolSource.KNOWN_LOCATION) }
    }

    override fun execute(invocation: ToolInvocation, timeoutMs: Int, transferFiles: Boolean): ToolResult {
        val steps = mutableListOf<ToolStepOutput>()
        for (command in invocation.commands) {
            val executed = if (command.isEmpty()) null else describe(command, invocation.workDir, invocation.environment)
            val commandLine = GeneralCommandLine(command)
            invocation.workDir?.let { commandLine.workDirectory = it }
            EnvironmentVariables.parse(invocation.environment)
                .forEach { commandLine.withEnvironment(it.name, it.value) }
            commandLine.charset = Charsets.UTF_8
            val step = try {
                val output = CapturingProcessHandler(commandLine).runProcess(timeoutMs)
                ToolStepOutput(command, output.exitCode, output.stdout, output.stderr, output.isTimeout, executed)
            } catch (e: Exception) {
                ToolStepOutput(command, -1, "", e.message ?: "Failed to start ${command.firstOrNull()}", false, executed)
            }
            steps += step
            if (!step.success) break
        }
        return ToolResult.fromSteps(steps)
    }

    /**
     * The exact line a user would paste into this platform's shell. Redaction happens before
     * quoting, so a masked value cannot leak through quoting either. Internal for unit tests.
     */
    internal fun describe(
        command: List<String>,
        workDir: File?,
        environment: List<String> = emptyList()
    ): ExecutedCommandLine {
        val redacted = CommandRedaction.redactAll(command)
        val directory = workDir?.absolutePath?.let(CommandRedaction::redactArgument)
        return ExecutedCommandLine(
            text = ShellCommandLine.line(redacted, directory, shell, environment),
            origin = CommandOrigin.LOCAL,
            workDir = directory
        )
    }

    override fun localPath(toolchainPath: String): String = toolchainPath
}
