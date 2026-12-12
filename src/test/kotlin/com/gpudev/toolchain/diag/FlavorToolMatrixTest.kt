/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.diag

import com.gpudev.toolchain.settings.ToolchainFlavor
import com.gpudev.toolchain.vulkan.VulkanTool
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FlavorToolMatrixTest {

    @Test
    fun `CUDA requires nvcc and keeps the historical optional tools`() {
        val requirements = FlavorToolMatrix.applicable(ToolchainFlavor.CUDA)

        assertEquals(listOf("nvcc"), FlavorToolMatrix.required(ToolchainFlavor.CUDA).map { it.label })
        assertEquals(
            listOf("nvcc", "ncu", "nsys", "compute-sanitizer", "cuda-gdb", "nvdisasm", "nvidia-smi"),
            requirements.map { it.label }
        )
        assertTrue(requirements.first().required)
        assertTrue(requirements.drop(1).none { it.required })
        assertEquals(emptyList<String>(), FlavorToolMatrix.notApplicable(ToolchainFlavor.CUDA))
    }

    @Test
    fun `VULKAN requires one shader compiler and never nvcc`() {
        assertEquals(
            listOf("shader compiler"),
            FlavorToolMatrix.required(ToolchainFlavor.VULKAN).map { it.label }
        )
        val compiler = FlavorToolMatrix.shaderCompiler(ToolchainFlavor.VULKAN)
        assertNotNull(compiler)
        assertEquals(
            listOf(VulkanTool.GLSLC, VulkanTool.GLSLANG_VALIDATOR),
            compiler!!.alternatives.map { (it as FlavorTool.Vulkan).tool }
        )
        assertTrue(compiler.accepts("glslc"))
        assertTrue(compiler.accepts("glslangValidator"))
        assertFalse(compiler.accepts("nvcc"))
        assertTrue(FlavorToolMatrix.probed(ToolchainFlavor.VULKAN).none { it.family == ToolFamily.CUDA })
        assertTrue(FlavorToolMatrix.notApplicableLabels(ToolchainFlavor.VULKAN).any { it.startsWith("nvcc ") })
    }

    @Test
    fun `BOTH requires nvcc and a shader compiler`() {
        assertEquals(
            listOf("nvcc", "shader compiler"),
            FlavorToolMatrix.required(ToolchainFlavor.BOTH).map { it.label }
        )
        assertEquals(emptyList<String>(), FlavorToolMatrix.notApplicable(ToolchainFlavor.BOTH))
        assertNotNull(FlavorToolMatrix.shaderCompiler(ToolchainFlavor.BOTH))
    }

    @Test
    fun `a CUDA profile has no shader compiler requirement and no N-A noise`() {
        assertNull(FlavorToolMatrix.shaderCompiler(ToolchainFlavor.CUDA))
        assertEquals(emptyList<String>(), FlavorToolMatrix.notApplicableLabels(ToolchainFlavor.CUDA))
        // nvdisasm and nvidia-smi are listed for applicability but not probed by the legacy report.
        assertEquals(
            listOf("nvcc", "ncu", "nsys", "compute-sanitizer", "cuda-gdb"),
            FlavorToolMatrix.probed(ToolchainFlavor.CUDA).map { it.label }
        )
    }

    @Test
    fun `optional Vulkan tools are all non-blocking`() {
        val optional = FlavorToolMatrix.applicable(ToolchainFlavor.VULKAN).filter { !it.required }
        assertEquals(listOf("spirv-dis", "spirv-val", "vulkaninfo", "renderdoccmd"), optional.map { it.label })
        assertTrue(optional.all { it.family == ToolFamily.VULKAN })
    }
}
