/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.tools

import com.gpudev.accelerator.analysis.OccupancyCalculator
import com.gpudev.accelerator.settings.ToolchainKind
import com.gpudev.accelerator.settings.ToolchainProfile

/**
 * One distinct GPU compute capability found on the target machine, already rendered as an nvcc
 * `-arch` value (`sm_120`, not `12.0`). GPUs that share a capability are folded into one entry so
 * the chosen `-arch` is unambiguous; [devices] remembers how many physical GPUs reported it.
 */
internal data class DetectedGpu(
    val name: String,
    val computeCapability: String,
    val arch: String,
    val devices: Int = 1
) {
    /** Display label, e.g. `NVIDIA GeForce RTX 5090 ×2` when two GPUs share the capability. */
    val label: String get() = if (devices > 1) "$name ×$devices" else name
}

/**
 * Pure parsing/formatting for compute-capability detection: `nvidia-smi` output to distinct
 * `-arch` candidates, arch formatting, preset validation, and the reason detection cannot run for
 * a profile. Kept free of IntelliJ/process state so it is unit-testable without a GPU or host.
 */
internal object ToolchainArchDetection {

    private val COMPUTE_CAPABILITY = Regex("""\d+\.\d+""")

    /**
     * Distinct GPUs from `nvidia-smi --query-gpu=name,compute_cap --format=csv,noheader`.
     * `[N/A]`, blank and malformed rows are skipped, as are capabilities that cannot form an
     * nvcc `-arch`. Order follows nvidia-smi (first sighting of each capability wins the name).
     */
    fun detectArchFromNvidiaSmiOutput(stdout: String): List<DetectedGpu> {
        val found = LinkedHashMap<String, DetectedGpu>()
        ToolchainDiagnostics.parseGpuNameAndCapability(stdout).forEach { device ->
            val capability = device.computeCapability ?: return@forEach
            val arch = archForComputeCapability(capability) ?: return@forEach
            val previous = found[capability]
            found[capability] = if (previous == null) {
                DetectedGpu(device.name.ifBlank { "GPU" }, capability, arch)
            } else {
                previous.copy(devices = previous.devices + 1)
            }
        }
        return found.values.toList()
    }

    /**
     * `12.0` -> `sm_120`, `8.6` -> `sm_86`: nvcc drops the dot and keeps both digits.
     * `null` for anything that is not a `major.minor` compute capability.
     */
    fun archForComputeCapability(computeCapability: String): String? {
        val capability = computeCapability.trim().removeSurrounding("[", "]").trim()
        if (!COMPUTE_CAPABILITY.matches(capability)) return null
        val parts = capability.split('.')
        val major = parts[0].toIntOrNull() ?: return null
        val minor = parts[1].toIntOrNull() ?: return null
        // Compute capability minors are always one digit; a longer one would make `sm_X` ambiguous.
        if (minor > 9) return null
        return "sm_$major$minor"
    }

    /** Normalized compute capability for an `-arch` value, via the shared occupancy parser. */
    fun computeCapabilityForArch(arch: String): String? =
        ToolchainDiagnostics.targetComputeCapability(arch)

    /** Whether the arch maps to a preset the occupancy calculator knows. */
    fun isKnownArch(arch: String): Boolean {
        val capability = computeCapabilityForArch(arch) ?: return false
        return OccupancyCalculator.PRESETS.any { it.computeCapability == capability }
    }

    /** Preset label for an arch (e.g. `Blackwell (RTX 50xx) — CC 12.0`), or `null` when unknown. */
    fun presetLabelFor(arch: String): String? {
        val capability = computeCapabilityForArch(arch) ?: return null
        return OccupancyCalculator.PRESETS.firstOrNull { it.computeCapability == capability }?.label
    }

    /**
     * Precise reason detection cannot run for [profile], or `null` when it can.
     * [clionProfileActive] says whether an open project currently resolves to this profile;
     * CLion's remote routing is only reachable through that project's active toolchain.
     */
    fun availabilityReason(profile: ToolchainProfile, clionProfileActive: Boolean): String? =
        when (profile.kind) {
            ToolchainKind.LOCAL -> null
            ToolchainKind.PLUGIN_SSH_SHARED_FS ->
                if (profile.remote.host.isBlank()) {
                    "Plugin SSH profile needs a host: fill in \"Host\" under Remote SSH before detecting."
                } else {
                    null
                }
            ToolchainKind.CLION_SSH_DEFAULT ->
                if (clionProfileActive) {
                    null
                } else {
                    "CLion SSH detection runs through the active toolchain only: " +
                        "select this profile for a project first."
                }
        }
}
