/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.nvcc

import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.toolchain.settings.ToolchainProfile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import com.gpudev.toolchain.diag.ToolchainDiagnostics

class ToolchainCudaRootTest {

    private val posixRoot = "/usr/local/cuda-12.4"

    @Test
    fun `derives every toolkit executable on the posix layout`() {
        assertEquals("$posixRoot/bin/nvcc", CudaToolkitPaths.derive(posixRoot, CudaTool.NVCC))
        assertEquals("$posixRoot/bin/ncu", CudaToolkitPaths.derive(posixRoot, CudaTool.NCU))
        assertEquals("$posixRoot/bin/nsys", CudaToolkitPaths.derive(posixRoot, CudaTool.NSYS))
        assertEquals("$posixRoot/bin/nvdisasm", CudaToolkitPaths.derive(posixRoot, CudaTool.NVDISASM))
        assertEquals(
            "$posixRoot/bin/compute-sanitizer",
            CudaToolkitPaths.derive(posixRoot, CudaTool.SANITIZER)
        )
        assertEquals("$posixRoot/bin/nvidia-smi", CudaToolkitPaths.derive(posixRoot, CudaTool.NVIDIA_SMI))
        assertEquals("$posixRoot/bin/cuda-gdb", CudaToolkitPaths.derive(posixRoot, CudaTool.CUDA_GDB))
    }

    @Test
    fun `trailing slashes never produce a doubled separator`() {
        assertEquals("$posixRoot/bin/nvcc", CudaToolkitPaths.derive("$posixRoot///", CudaTool.NVCC))
        assertEquals("/bin/nvcc", CudaToolkitPaths.derive("/", CudaTool.NVCC))
        assertEquals(
            "C:\\CUDA\\v12.4\\bin\\nvcc.exe",
            CudaToolkitPaths.derive("C:/CUDA/v12.4/", CudaTool.NVCC)
        )
    }

    @Test
    fun `windows shaped roots use the windows layout and exe suffix`() {
        val root = "C:\\Program Files\\NVIDIA GPU Computing Toolkit\\CUDA\\v12.4"
        assertTrue(CudaToolkitPaths.looksWindows(root))
        assertEquals(
            "$root\\bin\\nvcc.exe",
            CudaToolkitPaths.derive(root, CudaTool.NVCC)
        )
        assertEquals(
            "$root\\bin\\compute-sanitizer.exe",
            CudaToolkitPaths.derive(root, CudaTool.SANITIZER)
        )
        assertFalse(CudaToolkitPaths.looksWindows(posixRoot))
    }

    @Test
    fun `explicit per tool path wins over the toolkit root`() {
        val profile = ToolchainProfile(
            kind = ToolchainKind.LOCAL,
            cudaRoot = posixRoot,
            nvccPath = "/opt/custom/bin/nvcc",
            ncuPath = "/usr/bin/ncu"
        )

        assertEquals("/opt/custom/bin/nvcc", CudaToolkitPaths.effectivePath(profile, CudaTool.NVCC))
        assertEquals("/usr/bin/ncu", CudaToolkitPaths.effectivePath(profile, CudaTool.NCU))
        assertEquals("$posixRoot/bin/nsys", CudaToolkitPaths.effectivePath(profile, CudaTool.NSYS))
    }

    @Test
    fun `blank root keeps the previous behaviour`() {
        val profile = ToolchainProfile(kind = ToolchainKind.LOCAL, nvccPath = "/opt/custom/nvcc")

        assertEquals("/opt/custom/nvcc", CudaToolkitPaths.effectivePath(profile, CudaTool.NVCC))
        assertEquals("", CudaToolkitPaths.effectivePath(profile, CudaTool.NCU))
        assertNull(CudaToolkitPaths.derive("", CudaTool.NVCC))
        assertNull(CudaToolkitPaths.derive("   ", CudaTool.NVCC))
        assertTrue(CudaToolkitPaths.derivedTools(profile).isEmpty())
        assertNull(CudaToolkitPaths.toolkitSummary(profile))
    }

    @Test
    fun `derived tool list skips explicit paths and keeps a stable order`() {
        val profile = ToolchainProfile(
            kind = ToolchainKind.LOCAL,
            cudaRoot = posixRoot,
            nvccPath = "/custom/nvcc",
            cudaGdbPath = "/custom/cuda-gdb"
        )

        val derived = CudaToolkitPaths.derivedTools(profile)

        assertEquals(
            listOf(CudaTool.SANITIZER, CudaTool.NCU, CudaTool.NSYS, CudaTool.NVDISASM, CudaTool.NVIDIA_SMI),
            derived.map { it.tool }
        )
        assertTrue(derived.all { it.path.startsWith("$posixRoot/bin/") })
    }

    @Test
    fun `diagnostics header names the pinned toolkit`() {
        val profile = ToolchainProfile(
            name = "5090",
            kind = ToolchainKind.LOCAL,
            cudaRoot = posixRoot,
            nvccPath = "/custom/nvcc"
        )

        val header = ToolchainDiagnostics.formatHeader(profile, transferRequired = false)

        assertTrue(header.contains("Toolkit   : $posixRoot"))
        assertTrue(header.contains("derives compute-sanitizer"))
        assertFalse(header.contains("derives nvcc"))
    }
}
