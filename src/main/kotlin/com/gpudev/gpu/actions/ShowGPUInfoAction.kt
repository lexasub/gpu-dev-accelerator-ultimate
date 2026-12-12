/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.gpu.actions

import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfo
import com.gpudev.gpu.vulkaninfo.VulkanFailureKind
import com.gpudev.gpu.vulkaninfo.VulkanInfoLocations
import com.gpudev.gpu.vulkaninfo.VulkanInfoParser
import com.gpudev.gpu.vulkaninfo.VulkanInfoSummary
import com.gpudev.gpu.vulkaninfo.VulkanProbeResult
import com.gpudev.ui.console.GpuConsoleService
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.exec.ToolResult

/**
 * Prints real GPU/toolchain inventory into the GPU Dev console:
 * NVIDIA devices via nvidia-smi, Apple GPUs via system_profiler, Vulkan devices via vulkaninfo,
 * nvcc version.
 */
class ShowGPUInfoAction : AnAction() {

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        GpuToolchain.inBackground(project, "Detecting GPU devices", { _ ->
            buildString {
                val smi = GpuToolchain.nvidiaSmi(project)
                if (smi != null) {
                    val result = GpuToolchain.run(project,
                        listOf(
                            smi,
                            "--query-gpu=index,name,driver_version,memory.total,memory.used,utilization.gpu,temperature.gpu,power.draw",
                            "--format=csv"
                        )
                    )
                    append("NVIDIA GPUs (nvidia-smi):\n")
                    append(if (result.success) result.stdout else result.combined)
                    append('\n')
                } else {
                    append("NVIDIA: nvidia-smi not found\n")
                }

                if (SystemInfo.isMac) {
                    val result = GpuToolchain.runLocal(listOf("system_profiler", "SPDisplaysDataType"))
                    if (result.success) {
                        append("\nApple GPUs (system_profiler):\n")
                        append(result.stdout.trim())
                        append('\n')
                    }
                }

                append('\n')
                append(vulkanSection(project))
                append('\n')

                val nvcc = GpuToolchain.nvcc(project)
                if (nvcc != null) {
                    val version = GpuToolchain.run(project, listOf(nvcc, "--version"))
                    append("\nnvcc: $nvcc\n")
                    append(version.stdout.lines().lastOrNull { it.isNotBlank() } ?: "")
                    append('\n')
                } else {
                    append("\nnvcc: not found (set path in Settings | Tools | GPU Dev Accelerator)\n")
                }
            }
        }, { info ->
            GpuConsoleService.getInstance(project).print("GPU information", info)
        })
    }

    private fun vulkanSection(project: Project): String {
        val result = vulkanResult(project)
        return when (val probe = probe(result)) {
            is VulkanProbeResult.Success -> VulkanInfoSummary.format(probe.info)
            is VulkanProbeResult.Failure -> VulkanInfoSummary.failureMessage(probe.failure)
        }
    }

    /**
     * Runs vulkaninfo through the active profile. When the executable is missing locally, retry the
     * explicit well-known paths; a remote profile keeps its own failure because running a local
     * binary would report the wrong machine's GPU.
     */
    private fun vulkanResult(project: Project): ToolResult {
        val primary = GpuToolchain.run(project, VULKAN_SUMMARY)
        if (GpuToolchain.isRemote(project) || !isVulkanInfoMissing(primary)) return primary
        val candidate = VulkanInfoLocations.firstExecutable(System.getenv(VULKAN_SDK_ENV)) ?: return primary
        return GpuToolchain.runLocal(listOf(candidate, "--summary"))
    }

    private fun isVulkanInfoMissing(result: ToolResult): Boolean =
        when (val probe = probe(result)) {
            is VulkanProbeResult.Failure -> probe.failure.kind == VulkanFailureKind.VULKANINFO_MISSING
            is VulkanProbeResult.Success -> false
        }

    private fun probe(result: ToolResult): VulkanProbeResult =
        VulkanInfoParser.parseResult(result.exitCode, result.stdout, result.stderr, result.timedOut)

    private companion object {
        val VULKAN_SUMMARY = listOf("vulkaninfo", "--summary")
        const val VULKAN_SDK_ENV = "VULKAN_SDK"
    }
}
