/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

import com.gpudev.hostkit.remote.ClionRemoteToolchain
import com.gpudev.hostkit.remote.CommandShell
import com.gpudev.hostkit.remote.EnvironmentVariables
import com.gpudev.hostkit.remote.ExecutedCommandLine
import com.gpudev.hostkit.remote.HostShell
import com.gpudev.hostkit.remote.LocalCommandLine
import com.gpudev.hostkit.remote.PluginSshSharedFsTransport
import com.gpudev.hostkit.remote.RemoteTransport
import com.gpudev.hostkit.remote.TempArtifactPolicy
import com.gpudev.hostkit.remote.ToolArtifact
import com.gpudev.hostkit.remote.ToolArtifactKind
import com.gpudev.hostkit.remote.ToolInvocation
import com.gpudev.hostkit.remote.ToolResult
import com.gpudev.hostkit.remote.ToolStepOutput
import com.gpudev.toolchain.ResolvedToolchain
import com.gpudev.toolchain.ToolchainResolver
import com.gpudev.toolchain.nvcc.ResolvedTool
import com.gpudev.toolchain.nvcc.ToolSource
import com.gpudev.toolchain.settings.GpuDevSettings
import com.gpudev.toolchain.settings.ToolchainKind
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.configurations.PathEnvironmentVariableUtil
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import java.io.File
import java.lang.reflect.InvocationTargetException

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

/**
 * A [RemoteTransport] that also knows how a tool is found on the remote machine.
 *
 * The provenance-aware default lives here rather than in [RemoteTransport] because the well-known
 * locations it probes are supplied by the application's own tool catalog, not by the transport.
 */
internal interface RemoteToolTransport : RemoteTransport {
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
        val known = KnownToolLocations.probeRemotely(names.toList()) { command ->
            run(command, null, KnownToolLocations.PROBE_TIMEOUT_MS, emptyList())
        } ?: return null
        return ResolvedTool(known, ToolSource.KNOWN_LOCATION)
    }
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
    private val clionAdapterForProject: (Project) -> ToolExecutionAdapter? = { project ->
        ClionRemoteToolchain.current(project)?.let { transport ->
            RemoteToolExecutionAdapter(object : RemoteToolTransport, RemoteTransport by transport {})
        }
    },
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
            PluginSshSharedFsTransport(resolved.profile.remote.asRemoteTarget(), resolved.mapper)
                .asRemoteToolTransport()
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
        return KnownToolLocations.resolveLocally(names.toList())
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
    ): ExecutedCommandLine = LocalCommandLine.describe(command, workDir, environment, shell)

    override fun localPath(toolchainPath: String): String = toolchainPath
}
