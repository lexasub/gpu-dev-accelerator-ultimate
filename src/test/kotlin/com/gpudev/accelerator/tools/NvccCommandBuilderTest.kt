/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.tools

import com.gpudev.accelerator.settings.NvccBuildPreset
import com.gpudev.accelerator.settings.ToolchainProfile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class NvccCommandBuilderTest {

    @Test
    fun `default preset is release and matches nvcc optimisation default`() {
        assertEquals(NvccBuildPreset.RELEASE, NvccCommandOptions().preset)
        assertEquals(listOf("-O3"), NvccBuildPreset.RELEASE.nvccFlags)
        assertEquals(
            listOf("nvcc", "-c", "kernel.cu", "-O3", "-o", "kernel.o"),
            NvccCommandBuilder.compile("nvcc", "kernel.cu", "kernel.o", NvccCommandOptions())
        )
    }

    @Test
    fun `debug preset requests host and device debug info and no optimisation flag`() {
        assertEquals(listOf("-g", "-G"), NvccBuildPreset.DEBUG.nvccFlags)
        assertEquals(
            listOf("nvcc", "-c", "kernel.cu", "-g", "-G", "-o", "kernel.o"),
            NvccCommandBuilder.compile(
                "nvcc",
                "kernel.cu",
                "kernel.o",
                NvccCommandOptions(preset = NvccBuildPreset.DEBUG)
            )
        )
    }

    @Test
    fun `profile preset optimises and requests line info`() {
        assertEquals(listOf("-O3", "-lineinfo"), NvccBuildPreset.PROFILE.nvccFlags)
        assertEquals(
            listOf("nvcc", "-c", "kernel.cu", "-O3", "-lineinfo", "-o", "kernel.o"),
            NvccCommandBuilder.compile(
                "nvcc",
                "kernel.cu",
                "kernel.o",
                NvccCommandOptions(preset = NvccBuildPreset.PROFILE)
            )
        )
    }

    @Test
    fun `compile command preserves toolchain-mapped source and output paths`() {
        assertEquals(
            listOf(
                "/remote/cuda/bin/nvcc",
                "-c",
                "/remote/project/kernel.cu",
                "-O3",
                "--use_fast_math",
                "-arch=sm_90",
                "-o",
                "/remote/project/kernel.o"
            ),
            NvccCommandBuilder.compile(
                "/remote/cuda/bin/nvcc",
                "/remote/project/kernel.cu",
                "/remote/project/kernel.o",
                NvccCommandOptions("sm_90", "--use_fast_math")
            )
        )
    }

    @Test
    fun `compile command includes project root for repository-relative headers`() {
        assertEquals(
            listOf("nvcc", "-c", "/repo/kernels/common/kernel.cu", "-I", "/repo", "-O3", "-o", "/repo/kernel.o"),
            NvccCommandBuilder.compile(
                "nvcc",
                "/repo/kernels/common/kernel.cu",
                "/repo/kernel.o",
                NvccCommandOptions(includeDirectories = listOf("/repo"))
            )
        )
    }

    @Test
    fun `cubin command keeps configured options and requests source line metadata`() {
        assertEquals(
            listOf(
                "nvcc", "-cubin", "kernel.cu", "-I", "/repo", "-O3", "-lineinfo", "--use_fast_math",
                "-arch=sm_86", "-o", "kernel.cubin"
            ),
            NvccCommandBuilder.cubin(
                "nvcc",
                "kernel.cu",
                "kernel.cubin",
                NvccCommandOptions("sm_86", "--use_fast_math", listOf("/repo"), NvccBuildPreset.PROFILE)
            )
        )
    }

    @Test
    fun `ptx command keeps configured options and requests source line metadata`() {
        assertEquals(
            listOf(
                "nvcc", "-ptx", "kernel.cu", "-I", "/repo", "-O3", "-lineinfo", "--use_fast_math",
                "-arch=sm_90", "-o", "kernel.ptx"
            ),
            NvccCommandBuilder.ptx(
                "nvcc",
                "kernel.cu",
                "kernel.ptx",
                NvccCommandOptions("sm_90", "--use_fast_math", listOf("/repo"), NvccBuildPreset.PROFILE)
            )
        )
    }

    @Test
    fun `ptx command adds line info after the output path when the preset does not`() {
        assertEquals(
            listOf("nvcc", "-ptx", "/remote/project/kernel.cu", "-O3", "-o", "/remote/tmp/kernel.ptx", "-lineinfo"),
            NvccCommandBuilder.ptx(
                "nvcc",
                "/remote/project/kernel.cu",
                "/remote/tmp/kernel.ptx",
                NvccCommandOptions()
            )
        )
    }

    @Test
    fun `debug preset does not break ptx generation and keeps a single line info flag`() {
        assertEquals(
            listOf("nvcc", "-ptx", "kernel.cu", "-g", "-G", "-o", "kernel.ptx", "-lineinfo"),
            NvccCommandBuilder.ptx(
                "nvcc",
                "kernel.cu",
                "kernel.ptx",
                NvccCommandOptions(preset = NvccBuildPreset.DEBUG)
            )
        )
    }

    @Test
    fun `line info repeated in extra flags is still emitted once`() {
        val command = NvccCommandBuilder.cubin(
            "nvcc",
            "kernel.cu",
            "kernel.cubin",
            NvccCommandOptions(extraFlags = "-lineinfo", preset = NvccBuildPreset.PROFILE)
        )
        assertEquals(1, command.count { it == "-lineinfo" })
        assertEquals(listOf("nvcc", "-cubin", "kernel.cu", "-O3", "-lineinfo", "-o", "kernel.cubin"), command)
    }

    @Test
    fun `preset flags precede extra flags so the escape hatch wins`() {
        assertEquals(
            listOf("nvcc", "-c", "kernel.cu", "-O3", "-lineinfo", "-O0", "--use_fast_math", "-arch=sm_90", "-o", "kernel.o"),
            NvccCommandBuilder.compile(
                "nvcc",
                "kernel.cu",
                "kernel.o",
                NvccCommandOptions("sm_90", "-O0 --use_fast_math", preset = NvccBuildPreset.PROFILE)
            )
        )
    }

    @Test
    fun `preset flag repeated verbatim in extra flags is emitted once`() {
        assertEquals(
            listOf("nvcc", "-c", "kernel.cu", "-O3", "--use_fast_math", "-arch=sm_90", "-o", "kernel.o"),
            NvccCommandBuilder.compile(
                "nvcc",
                "kernel.cu",
                "kernel.o",
                NvccCommandOptions("sm_90", "-O3 --use_fast_math")
            )
        )
    }

    @Test
    fun `debug flags follow includes and precede the escape hatch and architecture`() {
        assertEquals(
            listOf(
                "nvcc", "-c", "kernel.cu", "-I", "/repo", "-g", "-G", "-DNDEBUG", "-arch=sm_90", "-o", "kernel.o"
            ),
            NvccCommandBuilder.compile(
                "nvcc",
                "kernel.cu",
                "kernel.o",
                NvccCommandOptions(
                    gpuArch = "sm_90",
                    extraFlags = "-DNDEBUG",
                    includeDirectories = listOf("/repo"),
                    preset = NvccBuildPreset.DEBUG
                )
            )
        )
    }

    @Test
    fun `link command keeps sources in order and appends preset options`() {
        assertEquals(
            listOf(
                "nvcc", "/repo/a.cu", "/repo/b.cu", "-I", "/repo", "-g", "-G", "-arch=sm_86", "-o", "/repo/app"
            ),
            NvccCommandBuilder.link(
                "nvcc",
                listOf("/repo/a.cu", "/repo/b.cu"),
                "/repo/app",
                NvccCommandOptions(
                    gpuArch = "sm_86",
                    includeDirectories = listOf("/repo"),
                    preset = NvccBuildPreset.DEBUG
                )
            )
        )
    }

    @Test
    fun `link command without explicit options ends at the output path`() {
        assertEquals(
            listOf("nvcc", "/repo/a.cu", "-O3", "-o", "/repo/app"),
            NvccCommandBuilder.link("nvcc", listOf("/repo/a.cu"), "/repo/app", NvccCommandOptions())
        )
    }

    @Test
    fun `options from profile carry the persisted preset`() {
        val profile = ToolchainProfile(
            gpuArch = "sm_90",
            extraNvccFlags = "-DNDEBUG",
            buildPreset = NvccBuildPreset.PROFILE
        )

        val options = NvccCommandOptions.fromProfile(profile)

        assertEquals("sm_90", options.gpuArch)
        assertEquals("-DNDEBUG", options.extraFlags)
        assertEquals(NvccBuildPreset.PROFILE, options.preset)
        assertEquals(emptyList<String>(), options.includeDirectories)
    }
}
