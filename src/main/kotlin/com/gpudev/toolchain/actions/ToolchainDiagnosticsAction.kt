/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.actions

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.Project
import com.gpudev.toolchain.settings.ToolchainPresentation
import com.gpudev.toolchain.diag.DiagnosticsReport
import com.gpudev.ui.console.GpuConsoleService
import com.gpudev.toolchain.diag.GpuDevice
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.exec.ToolInvocation
import com.gpudev.toolchain.diag.ToolProbe
import com.gpudev.toolchain.exec.ToolResult
import com.gpudev.toolchain.diag.ToolchainDiagnostics
import com.gpudev.toolchain.ToolchainResolver
import com.gpudev.toolchain.nvcc.CudaTool
import com.gpudev.toolchain.nvcc.ResolvedTool

/**
 * Prints a diagnostics report for the project-effective toolchain profile: backend/host, `-arch`
 * and build preset, version of every CUDA tool found through that profile, driver/GPU inventory,
 * and an explicit warning when the profile's compute capability does not match the GPU.
 *
 * Probes run off the EDT with a short per-tool timeout, so an unreachable remote host produces
 * `FAIL ... timed out` lines instead of blocking the IDE. Every probe failure is caught; the
 * action only reports, it never throws.
 */
class ToolchainDiagnosticsAction : AnAction() {

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        GpuToolchain.inBackground(project, "Checking GPU toolchain", { collect(project) }, { report ->
            GpuConsoleService.getInstance(project).print(TITLE, report.render(), error = report.blockingProblems > 0)
            notifyProblems(project, report)
        })
    }

    private fun collect(project: Project): DiagnosticsReport {
        val resolved = runCatching { ToolchainResolver.resolve(project) }.getOrNull()
        val profile = resolved?.profile ?: GpuToolchain.activeProfile(project)

        val probes = mutableListOf<ToolProbe>()
        probes += probe(project, "nvcc", required = true, tool = CudaTool.NVCC)
        probes += probe(project, "ncu", required = false, tool = CudaTool.NCU)
        probes += probe(project, "nsys", required = false, tool = CudaTool.NSYS)
        probes += probe(project, "compute-sanitizer", required = false, tool = CudaTool.SANITIZER)
        probes += probe(project, "cuda-gdb", required = false, tool = CudaTool.CUDA_GDB)

        val smi = runCatching { GpuToolchain.resolvedTool(project, CudaTool.NVIDIA_SMI) }.getOrNull()
        val devices = mutableListOf<GpuDevice>()
        probes += smiProbe(project, smi, devices)

        val caps = devices.mapNotNull { it.computeCapability }
        val mismatch = ToolchainDiagnostics.computeCapabilityMismatch(profile.gpuArch, caps)
        return DiagnosticsReport(profile, resolved?.transferRequired ?: false, probes, devices, mismatch)
    }

    @Suppress("ReturnCount")
    private fun smiProbe(project: Project, smi: ResolvedTool?, devices: MutableList<GpuDevice>): ToolProbe {
        if (smi == null) {
            return ToolchainDiagnostics.probeResult("nvidia-smi", false, null, null)
        }
        val executable = smi.path
        val query = runProbe(project, executable, GPU_QUERY)
        if (query?.success == true) {
            devices += ToolchainDiagnostics.parseGpuDevices(query.stdout)
        }
        var version = devices.firstNotNullOfOrNull { it.driverVersion }
        var failure: String? = null
        if (version == null) {
            val versionResult = runProbe(project, executable, listOf("--version"))
            version = versionResult
                ?.takeIf { it.success }
                ?.let { ToolchainDiagnostics.parseVersion("nvidia-smi", it.stdout, it.stderr) }
                ?.ifBlank { null }
            if (version == null) {
                failure = query?.let(ToolchainDiagnostics::failureDetail)
                    ?: versionResult?.let(ToolchainDiagnostics::failureDetail)
                    ?: "query produced no GPU rows"
            }
        }
        return if (version != null) {
            ToolProbe("nvidia-smi", false, executable, version, null, source = smi.source)
        } else {
            ToolProbe("nvidia-smi", false, executable, null, failure, source = smi.source)
        }
    }

    private fun probe(
        project: Project,
        name: String,
        required: Boolean,
        tool: CudaTool
    ): ToolProbe {
        val resolved = runCatching { GpuToolchain.resolvedTool(project, tool) }.getOrNull()
        val result = resolved?.let { runProbe(project, it.path, listOf("--version")) }
        return ToolchainDiagnostics.probeResult(
            name,
            required,
            resolved?.path,
            result,
            source = resolved?.source
        )
    }

    private fun runProbe(project: Project, executable: String, args: List<String>): ToolResult? =
        runCatching {
            GpuToolchain.execute(
                project,
                ToolInvocation(listOf(executable) + args),
                timeoutMsOverride = ToolchainDiagnostics.PROBE_TIMEOUT_MS
            )
        }.getOrNull()

    private fun notifyProblems(project: Project, report: DiagnosticsReport) {
        val group = NotificationGroupManager.getInstance().getNotificationGroup(NOTIFICATION_GROUP)
        val blocking = report.blockingProblems
        val profileName = ToolchainPresentation.displayName(report.profile)
        when {
            blocking > 0 -> {
                val names = report.probes.filter { it.required && !it.ok }.joinToString { it.name }
                group.createNotification(
                    "GPU toolchain: $blocking blocking problem${if (blocking == 1) "" else "s"}",
                    "$names unavailable for profile \"$profileName\". See the GPU Dev console for hints.",
                    NotificationType.WARNING
                ).notify(project)
            }
            report.mismatch != null -> group.createNotification(
                "GPU toolchain: profile does not match the GPU",
                report.mismatch,
                NotificationType.WARNING
            ).notify(project)
        }
    }

    private companion object {
        const val TITLE = "GPU toolchain diagnostics"
        const val NOTIFICATION_GROUP = "GPU Dev Accelerator"
        val GPU_QUERY = listOf(
            "--query-gpu=name,driver_version,compute_cap,memory.total",
            "--format=csv,noheader"
        )
    }
}
