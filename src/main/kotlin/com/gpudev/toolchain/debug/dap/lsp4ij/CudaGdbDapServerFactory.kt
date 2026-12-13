/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.dap.lsp4ij

import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.ToolchainResolver
import com.gpudev.toolchain.debug.dap.CudaGdbDapLaunchConfig
import com.gpudev.toolchain.debug.dap.CudaGdbDapRequest
import com.gpudev.toolchain.exec.PathMapper
import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.toolchain.settings.ToolchainPresentation
import com.gpudev.toolchain.settings.ToolchainRemoteSettings
import com.gpudev.toolchain.ssh.SshCommandLine
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.configurations.RunConfigurationOptions
import com.intellij.execution.process.OSProcessHandler
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.redhat.devtools.lsp4ij.dap.DebugMode
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions
import com.redhat.devtools.lsp4ij.dap.configurations.options.FileOptionConfigurable
import com.redhat.devtools.lsp4ij.dap.configurations.options.WorkingDirectoryConfigurable
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptor
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory
import com.redhat.devtools.lsp4ij.dap.descriptors.ServerReadyConfig
import java.nio.file.Files
import java.nio.file.Path

/**
 * LSP4IJ DAP server factory for cuda-gdb.
 *
 * Registered only when LSP4IJ is installed (optional dependency config-file). It launches our
 * stdio MI->DAP adapter, which in turn launches cuda-gdb.
 */
class CudaGdbDapServerFactory : DebugAdapterDescriptorFactory() {

    override fun isDebuggableFile(file: VirtualFile, project: Project): Boolean {
        val name = file.name
        return name.endsWith(".cu") || name.endsWith(".cuh") || name.endsWith(".cpp") ||
            name.endsWith(".c") || name.endsWith(".cxx")
    }

    override fun createDebugAdapterDescriptor(
        options: RunConfigurationOptions,
        environment: ExecutionEnvironment
    ): DebugAdapterDescriptor = CudaGdbDapDescriptor(options, environment, serverDefinition)
}

private class CudaGdbDapDescriptor(
    private val options: RunConfigurationOptions,
    private val environment: ExecutionEnvironment,
    serverDefinition: com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition?
) : DebugAdapterDescriptor(options, environment, serverDefinition) {

    private val logger = Logger.getInstance(CudaGdbDapDescriptor::class.java)

    override fun startServer(): ProcessHandler {
        val plan = resolvePlan()
        logger.info("Starting cuda-gdb DAP adapter: ${plan.commandDisplay}")
        val command = GeneralCommandLine(plan.command)
            .withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.CONSOLE)
        return OSProcessHandler(command)
    }

    override fun getServerReadyConfig(debugMode: DebugMode): ServerReadyConfig {
        // stdio transport: adapter speaks DAP over stdin/stdout immediately.
        return ServerReadyConfig(0)
    }

    override fun getDapParameters(): MutableMap<String, Any> = LinkedHashMap(resolvePlan().dapParameters)

    override fun getDebugMode(): DebugMode = resolveDebugMode(options)

    override fun getFileType(): com.intellij.openapi.fileTypes.FileType? = null

    private fun resolvePlan(): DapServerPlan {
        val project = environment.project
        val resolvedToolchain = runCatching { ToolchainResolver.resolve(project) }.getOrNull()
        val profile = resolvedToolchain?.profile
        val gdb = GpuToolchain.cudaGdb(project) ?: "cuda-gdb"
        val mode = resolveDebugMode(options)
        val optionArgs = extractOptionArgs(options, mode)
        val program = optionFile(options)
        val cwd = optionWorkingDirectory(options)

        return when (profile?.kind) {
            null, ToolchainKind.LOCAL -> localPlan(gdb, mode, program, cwd, optionArgs)
            ToolchainKind.PLUGIN_SSH_SHARED_FS -> remoteSharedFsPlan(
                RemotePlanInput(
                    gdb = gdb,
                    mode = mode,
                    program = program,
                    cwd = cwd,
                    optionArgs = optionArgs,
                    mapper = resolvedToolchain.mapper,
                    profileName = ToolchainPresentation.displayName(profile),
                    host = profile.remote.host.trim(),
                    remote = profile.remote
                )
            )
            ToolchainKind.CLION_SSH_DEFAULT -> error(CLION_REMOTE_REFUSAL)
        }
    }

    private fun localPlan(
        gdb: String,
        mode: DebugMode,
        program: String,
        cwd: String?,
        optionArgs: Map<String, Any?>
    ): DapServerPlan {
        val script = extractAdapterScriptLocal()
        val config = CudaGdbDapLaunchConfig(adapterScript = script.toString(), gdbPath = gdb)
        val dapParameters = dapParameters(mode, DapRequestInput(program, cwd, optionArgs, identityMapper(), identityMapper()))
        return DapServerPlan(config.adapterCommand(), dapParameters, config.adapterCommand().joinToString(" "))
    }

    private fun remoteSharedFsPlan(input: RemotePlanInput): DapServerPlan {
        if (input.host.isBlank()) {
            error("Set the host for toolchain \"${input.profileName}\" in Settings | Tools | GPU Dev Accelerator.")
        }

        val localScript = extractAdapterScriptShared(environment.project.basePath, input.program, input.cwd)
        val remoteScript = mapAbsolutePath(input.mapper, localScript.toString(), input.host)
        val remoteGdb = mapAbsolutePath(input.mapper, input.gdb, input.host)
        val remoteProgramMapper: (String) -> String = { mapAbsolutePath(input.mapper, it, input.host) }
        val remoteCwdMapper: (String) -> String = { mapAbsolutePath(input.mapper, it, input.host) }

        val config = CudaGdbDapLaunchConfig(adapterScript = remoteScript, gdbPath = remoteGdb)
        val remoteCommandTokens = config.adapterCommand()
        val localCwd = input.cwd?.trim()?.takeIf { it.isNotEmpty() }
        val effectiveDirectory = SshCommandLine.workDirectory(localCwd?.let(remoteCwdMapper), input.remote.target)
        val remoteCommand = SshCommandLine.remoteCommand(remoteCommandTokens, effectiveDirectory)
        val connection = SshCommandLine.connectionArgs(input.remote, "ssh")
        val command = connection.take(1) + INTERACTIVE_TTY + connection.drop(1) + remoteCommand
        val dapParameters = dapParameters(
            input.mode,
            DapRequestInput(input.program, localCwd, input.optionArgs, remoteProgramMapper, remoteCwdMapper)
        )
        return DapServerPlan(command, dapParameters, SshCommandLine.line(command))
    }
}

private data class DapServerPlan(
    val command: List<String>,
    val dapParameters: Map<String, Any>,
    val commandDisplay: String
)

private data class RemotePlanInput(
    val gdb: String,
    val mode: DebugMode,
    val program: String,
    val cwd: String?,
    val optionArgs: Map<String, Any?>,
    val mapper: PathMapper,
    val profileName: String,
    val host: String,
    val remote: ToolchainRemoteSettings
)

private data class DapRequestInput(
    val program: String,
    val cwd: String?,
    val optionArgs: Map<String, Any?>,
    val programMapper: (String) -> String,
    val cwdMapper: (String) -> String
)

private fun dapParameters(mode: DebugMode, input: DapRequestInput): Map<String, Any> {
    return when (mode) {
        DebugMode.ATTACH -> {
            val pid = CudaGdbDapRequest.attachPid(input.optionArgs)
            val args = CudaGdbDapRequest.attachArguments(input.optionArgs).toMutableMap()
            val safePid = pid ?: 0
            args["pid"] = safePid
            args["processId"] = safePid
            args
        }
        else -> CudaGdbDapRequest.launchArguments(
            program = input.program,
            cwd = input.cwd,
            optionArgs = input.optionArgs,
            programMapper = input.programMapper,
            cwdMapper = input.cwdMapper
        )
    }
}

private fun resolveDebugMode(options: RunConfigurationOptions): DebugMode {
    val fromOptions = (options as? DAPRunConfigurationOptions)?.debugMode
    if (fromOptions == DebugMode.ATTACH || fromOptions == DebugMode.LAUNCH) return fromOptions
    return when ((options as? DAPRunConfigurationOptions)?.attachConfiguration?.isNotBlank()) {
        true -> DebugMode.ATTACH
        else -> DebugMode.LAUNCH
    }
}

private fun extractOptionArgs(options: RunConfigurationOptions, mode: DebugMode): Map<String, Any?> {
    val dapOptions = options as? DAPRunConfigurationOptions ?: return emptyMap()
    val primary = when (mode) {
        DebugMode.ATTACH -> dapOptions.attachConfiguration
        else -> dapOptions.launchConfiguration
    }
    val parsed = CudaGdbDapRequest.parseJsonObject(primary)
    if (parsed.isNotEmpty()) return parsed
    return CudaGdbDapRequest.parseJsonObject(dapOptions.dapParameters)
}

private fun optionFile(options: RunConfigurationOptions): String =
    (options as? FileOptionConfigurable)?.file?.trim().orEmpty()

private fun optionWorkingDirectory(options: RunConfigurationOptions): String? =
    (options as? WorkingDirectoryConfigurable)?.workingDirectory?.trim()?.takeIf { it.isNotEmpty() }

private fun extractAdapterScriptLocal(): Path {
    val dir = Path.of(System.getProperty("java.io.tmpdir"), "gpudev-cuda-gdb-dap")
    Files.createDirectories(dir)
    return writeAdapterScript(dir)
}

private fun extractAdapterScriptShared(projectBasePath: String?, program: String, cwd: String?): Path {
    val localBase = pickSharedBaseDir(projectBasePath, program, cwd)
    val dir = localBase.resolve(".gpudev").resolve("dap")
    Files.createDirectories(dir)
    return writeAdapterScript(dir)
}

private fun pickSharedBaseDir(projectBasePath: String?, program: String, cwd: String?): Path {
    val candidates = listOfNotNull(
        cwd?.trim()?.takeIf { it.isNotEmpty() }?.let { Path.of(it) },
        program.trim().takeIf { it.isNotEmpty() }?.let { Path.of(it).parent },
        projectBasePath?.let { Path.of(it) }
    )
    return candidates.firstOrNull() ?: Path.of(System.getProperty("java.io.tmpdir"), "gpudev-cuda-gdb-dap")
}

private fun writeAdapterScript(dir: Path): Path {
    val target = CudaGdbDapRequest.stableAdapterScriptPath(dir)
    val resource = CudaGdbDapServerFactory::class.java.getResourceAsStream(ADAPTER_RESOURCE)
        ?: error("Missing $ADAPTER_RESOURCE resource")
    resource.use { input ->
        Files.newOutputStream(target).use { output -> input.copyTo(output) }
    }
    target.toFile().setExecutable(true)
    return target
}

private fun mapAbsolutePath(mapper: PathMapper, path: String, host: String): String {
    if (!isAbsolutePath(path)) return path
    return mapper.toRemote(path) ?: error(unmappedMessage(path, host))
}

private fun isAbsolutePath(value: String): Boolean {
    if (value.startsWith("/")) return true
    return value.length >= 3 && value[1] == ':' && value[0].isLetter() &&
        (value[2] == '/' || value[2] == '\\')
}

private fun identityMapper(): (String) -> String = { it }

private fun unmappedMessage(path: String, host: String): String =
    "No shared-filesystem path mapping for '$path' on '$host'; check this toolchain's " +
        "local and remote roots in Settings | Tools | GPU Dev Accelerator"

private const val ADAPTER_RESOURCE = "/dap/cuda_gdb_dap_adapter.py"
private const val INTERACTIVE_TTY = "-tt"
private const val CLION_REMOTE_REFUSAL =
    "The active CLion toolchain is remote and CLion's deployment API cannot host an interactive " +
        "cuda-gdb DAP session. Select a Local or Plugin SSH (shared filesystem) toolchain."
