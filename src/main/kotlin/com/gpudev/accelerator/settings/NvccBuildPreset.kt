/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.settings

import com.intellij.util.xmlb.Converter

/**
 * Named nvcc flag preset selected per [ToolchainProfile].
 *
 * The constant names are persisted verbatim by [NvccBuildPresetConverter], so treat them as a
 * stable schema: renaming one would reset the setting for every existing profile.
 */
enum class NvccBuildPreset(
    val label: String,
    /** One-line explanation shown as the settings tooltip. */
    val description: String,
    /** Flags this preset contributes, in command-line order. */
    val nvccFlags: List<String>
) {
    DEBUG(
        label = "Debug",
        description = "-g -G: host and device debug info; -G keeps device code unoptimised for cuda-gdb.",
        nvccFlags = listOf("-g", "-G")
    ),
    RELEASE(
        label = "Release",
        description = "-O3: optimised code without debug info (nvcc's default optimisation level).",
        nvccFlags = listOf("-O3")
    ),
    PROFILE(
        label = "Profile",
        description = "-O3 -lineinfo: optimised code plus source line info for ncu/nsys profiling.",
        nvccFlags = listOf("-O3", "-lineinfo")
    );

    companion object {
        /** Used for profiles that never picked a preset, including pre-preset settings XML. */
        val DEFAULT: NvccBuildPreset = RELEASE
    }
}

/**
 * Persists [NvccBuildPreset] by its stable constant name. Unknown names (for example after
 * downgrading from a build with more presets) fall back to [NvccBuildPreset.DEFAULT] instead of
 * failing the whole settings load.
 */
class NvccBuildPresetConverter : Converter<NvccBuildPreset>() {
    override fun fromString(value: String): NvccBuildPreset =
        NvccBuildPreset.values().firstOrNull { it.name == value.trim() } ?: NvccBuildPreset.DEFAULT

    override fun toString(value: NvccBuildPreset): String = value.name
}
