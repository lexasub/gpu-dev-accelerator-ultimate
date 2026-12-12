/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.util.Key
import com.gpudev.toolchain.settings.GpuDevSettings
import com.gpudev.toolchain.settings.ProjectGpuDevSettings
import com.gpudev.toolchain.settings.ToolchainProfile
import java.io.File
import com.gpudev.toolchain.exec.ExecutedCommandReporter
import com.gpudev.toolchain.exec.LocalToolExecutionAdapter
import com.gpudev.toolchain.exec.ToolExecutionAdapter
import com.gpudev.toolchain.exec.ToolExecutionRouter
import com.gpudev.toolchain.exec.ToolInvocation
import com.gpudev.toolchain.exec.ToolResult
import com.gpudev.toolchain.nvcc.CudaTool
import com.gpudev.toolchain.nvcc.ResolvedTool
import com.gpudev.toolchain.vulkan.VulkanTool
import com.gpudev.ui.console.GpuConsoleService

/**
 * Locates and runs external GPU toolchain binaries off the EDT.
 */
@Suppress("TooManyFunctions")
object GpuToolchain {

    private val LOG = Logger.getInstance(GpuToolchain::class.java)
    private val executionRouter = ToolExecutionRouter()

    fun nvcc(project: Project): String? = toolPath(project, CudaTool.NVCC)
    fun nvdisasm(project: Project): String? {
        resolvedTool(project, CudaTool.NVDISASM as GpuTool)?.let { return it.path }
        val nvccPath = resolvedTool(project, CudaTool.NVCC as GpuTool)?.path ?: return null
        val separator = maxOf(nvccPath.lastIndexOf('/'), nvccPath.lastIndexOf('\\'))
        if (separator < 0) return null
        val executable = if (nvccPath.endsWith(".exe", ignoreCase = true)) "nvdisasm.exe" else "nvdisasm"
        return nvccPath.substring(0, separator + 1) + executable
    }
    fun sanitizer(project: Project): String? = toolPath(project, CudaTool.SANITIZER)
    fun ncu(project: Project): String? = toolPath(project, CudaTool.NCU)
    fun ncuForReports(project: Project): String? = toolPath(project, CudaTool.NCU, "ncu")
    fun cudaGdb(project: Project): String? = toolPath(project, CudaTool.CUDA_GDB)
    fun nsys(project: Project): String? = toolPath(project, CudaTool.NSYS)
    fun nvidiaSmi(project: Project): String? = toolPath(project, CudaTool.NVIDIA_SMI)

    fun glslc(project: Project): String? = toolPath(project, VulkanTool.GLSLC)
    fun glslangValidator(project: Project): String? = toolPath(project, VulkanTool.GLSLANG_VALIDATOR)
    fun spirvDis(project: Project): String? = toolPath(project, VulkanTool.SPIRV_DIS)
    fun spirvVal(project: Project): String? = toolPath(project, VulkanTool.SPIRV_VAL)
    fun vulkanInfo(project: Project): String? = toolPath(project, VulkanTool.VULKANINFO)
    fun renderdoc(project: Project): String? = toolPath(project, VulkanTool.RENDERDOC)

    /** Generic lookup by stable tool id (e.g. `cuda:nvcc`, `vulkan:glslc`) or executable name. */
    fun toolPath(project: Project, toolId: String): String? =
        GpuToolResolver.byId(toolId)?.let { toolPath(project, it) }

    /** Generic resolution for any registered GPU tool. */
    fun toolPath(project: Project, tool: GpuTool, vararg names: String): String? =
        resolvedTool(project, tool, names.toList())?.path

    /** Resolution with provenance for any registered GPU tool. */
    internal fun resolvedTool(project: Project, tool: GpuTool, names: List<String> = tool.aliases()): ResolvedTool? =
        GpuToolResolver.resolve(executor(project), activeProfile(project), tool, names)

    /** Resolution with provenance, used by diagnostics and the wizard summary. */
    internal fun resolvedTool(project: Project, tool: CudaTool): ResolvedTool? =
        resolvedTool(project, tool as GpuTool, tool.aliases())

    /** Vulkan counterpart of [resolvedTool], same precedence and provenance. */
    internal fun resolvedVulkanTool(project: Project, tool: VulkanTool): ResolvedTool? =
        resolvedTool(project, tool as GpuTool, tool.aliases())

    /**
     * The profile that currently governs [project]: per-run override, then the project
     * selection, then the application selection. Every tool helper below funnels through this,
     * so choosing a profile for a project changes all actions without per-callsite wiring.
     */
    fun activeProfile(project: Project): ToolchainProfile = ToolchainResolver.resolve(project).profile

    /** Remembers which profile [actionId] last ran against, for per-action history. */
    fun recordProfileUsage(project: Project, actionId: String, profile: ToolchainProfile = activeProfile(project)) {
        runCatching { ProjectGpuDevSettings.getInstance(project).recordUsage(actionId, profile.id) }
    }

    /** True when the active toolchain backend is CLion's remote SSH toolchain. */
    fun isRemote(project: Project): Boolean = executor(project) !is LocalToolExecutionAdapter


    internal fun execute(
        project: Project,
        invocation: ToolInvocation,
        actionId: String? = null,
        timeoutMsOverride: Int? = null
    ): ToolResult {
        val resolved = ToolchainResolver.resolve(project)
        if (actionId != null) recordProfileUsage(project, actionId, resolved.profile)
        val timeout = timeoutMsOverride ?: timeoutMs(resolved.profile)
        val withEnvironment = if (resolved.profile.environment.isEmpty()) {
            invocation
        } else {
            // Invocation-local entries win over profile defaults for the same key.
            invocation.copy(environment = invocation.environment + resolved.profile.environment)
        }
        val result = executor(project).execute(withEnvironment, timeout, resolved.transferRequired)
        ExecutedCommandReporter.record(project, actionId, withEnvironment.command, result)
        return result
    }

    fun run(project: Project, command: List<String>, workDir: File? = null): ToolResult =
        execute(project, ToolInvocation(command, workDir))

    fun localPath(project: Project, toolchainPath: String): String? =
        executor(project).localPath(toolchainPath)

    private fun executor(project: Project): ToolExecutionAdapter {
        val resolved = ToolchainResolver.resolve(project)
        return CachedToolExecutionAdapter(project, ToolchainResolver.cacheKey(resolved)) {
            executionRouter.adapter(project, resolved)
        }.get()
    }

    private fun timeoutMs(profile: ToolchainProfile): Int =
        (profile.toolTimeoutSeconds * 1000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    private fun timeoutMs(): Int = timeoutMs(GpuDevSettings.getInstance().state.selectedProfile())

    /** Always runs on the local machine; bypasses the CLion remote toolchain. */
    fun runLocal(command: List<String>, workDir: File? = null): ToolResult =
        executionRouter.localAdapter.execute(ToolInvocation(command, workDir), timeoutMs(), transferFiles = false)

    /** Runs [work] under a background progress task, then [onDone] on the EDT. */
    fun <T> inBackground(project: Project, title: String, work: (ProgressIndicator) -> T, onDone: (T) -> Unit) {
        object : Task.Backgroundable(project, title, true) {
            private var result: T? = null
            override fun run(indicator: ProgressIndicator) {
                result = work(indicator)
            }

            override fun onSuccess() {
                @Suppress("UNCHECKED_CAST")
                ApplicationManager.getApplication().invokeLater { onDone(result as T) }
            }

            override fun onThrowable(error: Throwable) {
                val message = error.localizedMessage ?: error.javaClass.simpleName
                LOG.warn("Background task failed: $title", error)
                ApplicationManager.getApplication().invokeLater {
                    GpuConsoleService.getInstance(project).print(title, message, error = true)
                    NotificationGroupManager.getInstance().getNotificationGroup("GPU Dev Accelerator")
                        .createNotification("GPU tool operation failed", message, NotificationType.ERROR)
                        .notify(project)
                }
            }
        }.queue()
    }
}

/**
 * Caches the resolved [ToolExecutionAdapter] for the lifetime of one project and one settings
 * fingerprint.
 *
 * Picking the adapter is expensive on CLion: it reflects through `CPPToolchains`,
 * `RemoteUtil.getCredentials` and friends. Console filters call [GpuToolchain.localPath] for
 * every diagnostic line (synchronously on the EDT), so the choice must not be recomputed per line.
 * The result lives in project user data instead of a static map, so the project — and the adapter
 * holding it — become collectable together; nothing keeps a closed project alive.
 *
 * Invalidation: the cached adapter is reused while [key] (selected profile and its full settings
 * fingerprint) is unchanged. Changing the selected toolchain or any of its fields recomputes the
 * adapter on the next call, so no project reload is needed.
 */
internal class CachedToolExecutionAdapter(
    private val project: Project,
    private val key: String,
    private val compute: () -> ToolExecutionAdapter
) {
    fun get(): ToolExecutionAdapter {
        project.getUserData(ADAPTER_KEY)?.takeIf { it.key == key }?.let { return it.adapter }
        return synchronized(LOCK) {
            project.getUserData(ADAPTER_KEY)?.takeIf { it.key == key }?.adapter
                ?: compute().also { project.putUserData(ADAPTER_KEY, CachedAdapter(key, it)) }
        }
    }

    private data class CachedAdapter(val key: String, val adapter: ToolExecutionAdapter)

    private companion object {
        val ADAPTER_KEY: Key<CachedAdapter> = Key.create("gpudev.execution.adapter")

        /** Stable lock: this wrapper may be allocated per call, so `this` would never contend. */
        val LOCK = Any()
    }
}
