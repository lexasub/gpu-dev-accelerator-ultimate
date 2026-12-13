/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.diag

import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.toolchain.settings.ToolchainProfile
import com.intellij.openapi.project.Project
import com.gpudev.toolchain.ToolchainResolver
import com.gpudev.toolchain.exec.LocalToolExecutionAdapter
import com.gpudev.toolchain.exec.asRemoteTarget
import com.gpudev.toolchain.exec.asRemoteToolTransport
import com.gpudev.toolchain.exec.asToolExecutionAdapter
import com.gpudev.toolchain.exec.RemoteToolExecutionAdapter
import com.gpudev.toolchain.exec.ToolExecutionAdapter
import com.gpudev.hostkit.remote.ToolInvocation
import com.gpudev.toolchain.nvcc.CudaTool
import com.gpudev.toolchain.nvcc.CudaToolResolver
import com.gpudev.hostkit.remote.ClionRemoteToolchain
import com.gpudev.hostkit.remote.PluginSshSharedFsTransport

/** Outcome of probing one edited toolchain profile for its GPU compute capability. */
internal sealed interface ArchDetectionOutcome {
    /** One or more distinct capabilities were found; more than one needs a user choice. */
    data class Found(val devices: List<DetectedGpu>) : ArchDetectionOutcome

    /** Detection cannot run for this profile kind/config; [reason] explains what to fix. */
    data class Unavailable(val reason: String) : ArchDetectionOutcome

    /** Detection ran but failed; [reason] is a one-line, user-facing explanation. */
    data class Failed(val reason: String) : ArchDetectionOutcome
}

/**
 * Runs `nvidia-smi --query-gpu=name,compute_cap` against the **profile being edited**, not the
 * active one: local profiles run locally, Plugin SSH profiles open their own SSH connection with
 * that profile's settings, and CLion profiles reuse CLion's routing only when [project] resolves
 * to the profile (the caller decides that). Every call is synchronous and bounded by
 * [TIMEOUT_MS]; callers must invoke it off the EDT.
 */
internal object ToolchainArchDetector {

    const val TIMEOUT_MS = 10_000
    private val QUERY = listOf("--query-gpu=name,compute_cap", "--format=csv,noheader")

    fun detect(profile: ToolchainProfile, project: Project?): ArchDetectionOutcome =
        when (profile.kind) {
            ToolchainKind.LOCAL -> detectWith(LocalToolExecutionAdapter(), profile, "on this machine")
            ToolchainKind.PLUGIN_SSH_SHARED_FS -> detectOverPluginSsh(profile, project)
            ToolchainKind.CLION_SSH_DEFAULT -> detectOverClion(profile, project)
        }

    private fun detectOverPluginSsh(profile: ToolchainProfile, project: Project?): ArchDetectionOutcome {
        val host = profile.remote.host.trim()
        if (host.isEmpty()) {
            return ArchDetectionOutcome.Unavailable(
                "Plugin SSH profile needs a host: fill in \"Host\" under Remote SSH before detecting."
            )
        }
        val mapper = ToolchainResolver.mapperFor(profile, project?.basePath)
        val transport = PluginSshSharedFsTransport(profile.remote.asRemoteTarget(), mapper)
        val adapter = RemoteToolExecutionAdapter(transport.asRemoteToolTransport())
        return detectWith(adapter, profile, "on $host")
    }

    private fun detectOverClion(profile: ToolchainProfile, project: Project?): ArchDetectionOutcome {
        if (project == null) {
            return ArchDetectionOutcome.Unavailable(
                "CLion SSH detection runs through the active toolchain only: " +
                    "select this profile for an open project first."
            )
        }
        val adapter = ClionRemoteToolchain.current(project)?.asToolExecutionAdapter()
            ?: return ArchDetectionOutcome.Failed(
                "The CLion default SSH toolchain is not available; detection needs a CLion SSH toolchain."
            )
        return detectWith(adapter, profile, "on the CLion remote host")
    }

    @Suppress("ReturnCount")
    private fun detectWith(
        adapter: ToolExecutionAdapter,
        profile: ToolchainProfile,
        where: String
    ): ArchDetectionOutcome {
        val executable = runCatching {
            CudaToolResolver.resolve(adapter, profile, CudaTool.NVIDIA_SMI, listOf("nvidia-smi"))?.path
        }.getOrNull()
            ?: return ArchDetectionOutcome.Failed("nvidia-smi was not found $where.")
        val result = runCatching {
            adapter.execute(
                ToolInvocation(listOf(executable) + QUERY, environment = profile.environment),
                TIMEOUT_MS,
                transferFiles = false
            )
        }.getOrElse {
            return ArchDetectionOutcome.Failed(
                "Could not run nvidia-smi $where: ${it.message ?: it.javaClass.simpleName}"
            )
        }
        if (result.timedOut) {
            return ArchDetectionOutcome.Failed(
                "nvidia-smi $where did not answer within ${TIMEOUT_MS / 1000} s."
            )
        }
        if (!result.success) {
            return ArchDetectionOutcome.Failed(
                "nvidia-smi $where failed: ${ToolchainDiagnostics.failureDetail(result)}"
            )
        }
        val devices = ToolchainArchDetection.detectArchFromNvidiaSmiOutput(result.stdout)
        if (devices.isEmpty()) {
            return ArchDetectionOutcome.Failed(
                "nvidia-smi $where reported no compute capability; the NVIDIA driver may be too old " +
                    "(compute_cap needs 440+) or no GPU is visible."
            )
        }
        return ArchDetectionOutcome.Found(devices)
    }
}
