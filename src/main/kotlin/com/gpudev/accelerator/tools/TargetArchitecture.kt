/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.tools

import com.gpudev.accelerator.analysis.OccupancyCalculator
import com.intellij.openapi.project.Project

/**
 * The GPU the active toolchain profile compiles for. Both the launch inspections and the
 * occupancy inlay need the same answer, so it is resolved in one place.
 *
 * [device] falls back to the first preset (Volta) for a blank or unrecognized `-arch`, exactly
 * like the interactive occupancy dialog; [arch] stays `null` in that case so messages never
 * claim a specific SM the user did not configure.
 */
object TargetArchitecture {

    data class Target(val device: OccupancyCalculator.DeviceSpec, val arch: String?)

    fun forProject(project: Project): Target {
        val arch = runCatching { GpuToolchain.activeProfile(project).gpuArch }
            .getOrNull()
            ?.trim()
            .orEmpty()
        val device = OccupancyCalculator.PRESETS[OccupancyCalculator.presetIndexForArch(arch)]
        return Target(device, archLabel(arch))
    }

    /** `sm_86` for `sm_86`, `-arch=sm_86`, `compute_86a`, `8.6`; `null` when unrecognized. */
    fun archLabel(arch: String): String? {
        val capability = OccupancyCalculator.computeCapabilityOf(arch) ?: return null
        val preset = OccupancyCalculator.PRESETS.firstOrNull { it.computeCapability == capability }
            ?: return null
        return "sm_" + preset.computeCapability.replace(".", "")
    }
}
