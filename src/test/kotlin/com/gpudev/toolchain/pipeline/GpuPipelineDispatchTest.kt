/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.pipeline

import com.gpudev.toolchain.ToolDomain
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GpuPipelineDispatchTest {

    @Test
    fun `source artifact kind resolves by extension`() {
        assertEquals(SourceArtifactKind.CUDA_SOURCE, SourceArtifactKind.fromExtension("cu"))
        assertEquals(SourceArtifactKind.CUDA_SOURCE, SourceArtifactKind.fromExtension("CU"))
        assertEquals(SourceArtifactKind.SPIRV_BINARY, SourceArtifactKind.fromExtension("spv"))
        assertEquals(SourceArtifactKind.CUBIN_BINARY, SourceArtifactKind.fromExtension("cubin"))
        assertEquals(SourceArtifactKind.PTX_TEXT, SourceArtifactKind.fromExtension("ptx"))
        assertNull(SourceArtifactKind.fromExtension("txt"))
        assertNull(SourceArtifactKind.fromExtension(""))
        assertNull(SourceArtifactKind.fromExtension(null))
    }

    @Test
    fun `shader source kind is recognized from shader extensions`() {
        // Stage detection remains content-aware (ShaderFiles), but source-kind dispatch can classify
        // shader extensions so unified compile actions route them consistently.
        assertEquals(SourceArtifactKind.SHADER_SOURCE, SourceArtifactKind.fromExtension("glsl"))
        assertEquals(SourceArtifactKind.SHADER_SOURCE, SourceArtifactKind.fromExtension("vert"))
        assertEquals(SourceArtifactKind.SHADER_SOURCE, SourceArtifactKind.fromExtension("hlsl"))
        assertTrue(SourceArtifactKind.SHADER_SOURCE.isCompilableSource)
        assertTrue(SourceArtifactKind.CUDA_SOURCE.isCompilableSource)
        assertFalse(SourceArtifactKind.SPIRV_BINARY.isCompilableSource)
    }

    @Test
    fun `dispatch recognizes cuda and spirv extensions`() {
        assertTrue(GpuPipelineDispatch.isCudaSourceExtension("cu"))
        assertFalse(GpuPipelineDispatch.isCudaSourceExtension("spv"))
        assertTrue(GpuPipelineDispatch.isSpirvBinaryExtension("spv"))
        assertTrue(GpuPipelineDispatch.isSpirvBinaryExtension("SPV"))
        assertFalse(GpuPipelineDispatch.isSpirvBinaryExtension("cu"))
    }

    @Test
    fun `dispatch recognizes shader sources and compile capability`() {
        assertTrue(GpuPipelineDispatch.isShaderSourceExtension("glsl"))
        assertTrue(GpuPipelineDispatch.isShaderSourceExtension("comp"))
        assertFalse(GpuPipelineDispatch.isShaderSourceExtension("cu"))
        assertTrue(GpuPipelineDispatch.canCompileExtension("cu"))
        assertTrue(GpuPipelineDispatch.canCompileExtension("vert"))
        assertTrue(GpuPipelineDispatch.canCompileExtension("hlsl"))
        assertFalse(GpuPipelineDispatch.canCompileExtension("spv"))
        assertFalse(GpuPipelineDispatch.canCompileExtension("ptx"))
    }

    @Test
    fun `disassembly targets cover cuda and vulkan and expose future isa extension points`() {
        assertEquals(
            listOf(DisassemblyTarget.PTX, DisassemblyTarget.SASS),
            DisassemblyTarget.implementedForInput(SourceArtifactKind.CUDA_SOURCE)
        )
        assertEquals(
            listOf(DisassemblyTarget.SPIRV_ASM),
            DisassemblyTarget.implementedForInput(SourceArtifactKind.SPIRV_BINARY)
        )

        val vulkanBinaryTargets = DisassemblyTarget.forInput(SourceArtifactKind.SPIRV_BINARY)
        assertEquals(
            listOf(
                DisassemblyTarget.SPIRV_ASM,
                DisassemblyTarget.VULKAN_ISA,
                DisassemblyTarget.AMD_ISA,
                DisassemblyTarget.NV_SHADER_ISA
            ),
            vulkanBinaryTargets
        )
        assertTrue(DisassemblyTarget.SPIRV_ASM.implemented)
        assertFalse(DisassemblyTarget.VULKAN_ISA.implemented)
        assertFalse(DisassemblyTarget.AMD_ISA.implemented)
        assertFalse(DisassemblyTarget.NV_SHADER_ISA.implemented)
        assertEquals(ToolDomain.VULKAN, DisassemblyTarget.AMD_ISA.domain)
        assertEquals(ToolDomain.VULKAN, DisassemblyTarget.NV_SHADER_ISA.domain)
    }

    @Test
    fun `default disassembly target is resolved from artifact extension`() {
        assertEquals(DisassemblyTarget.SPIRV_ASM, GpuPipelineDispatch.defaultDisassemblyTargetForExtension("spv"))
        // CUDA source has two implemented targets (PTX/SASS), so the default is ambiguous.
        assertNull(GpuPipelineDispatch.defaultDisassemblyTargetForExtension("cu"))
        assertNull(GpuPipelineDispatch.defaultDisassemblyTargetForExtension("unknown"))
        assertTrue(GpuPipelineDispatch.canDisassembleExtension("spv"))
        assertTrue(GpuPipelineDispatch.canDisassembleExtension("cu"))
        assertFalse(GpuPipelineDispatch.canDisassembleExtension("png"))
    }

    @Test
    fun `dispatch reports implemented targets for disassemblable extensions`() {
        assertEquals(
            listOf(DisassemblyTarget.SPIRV_ASM),
            GpuPipelineDispatch.implementedDisassemblyTargetsForExtension("spv")
        )
        assertEquals(
            emptyList<DisassemblyTarget>(),
            GpuPipelineDispatch.implementedDisassemblyTargetsForExtension("cubin")
        )
        assertEquals(
            emptyList<DisassemblyTarget>(),
            GpuPipelineDispatch.disassemblyTargetsForExtension("png")
        )
    }

    @Test
    fun `compile labels are stable per source kind`() {
        assertEquals("Compile CUDA", GpuPipelineDispatch.compileLabel(SourceArtifactKind.CUDA_SOURCE))
        assertEquals("Compile Shader to SPIR-V", GpuPipelineDispatch.compileLabel(SourceArtifactKind.SHADER_SOURCE))
        assertNull(GpuPipelineDispatch.compileLabel(SourceArtifactKind.SPIRV_BINARY))
        assertNull(GpuPipelineDispatch.compileLabel(SourceArtifactKind.PTX_TEXT))
        assertEquals("Compile CUDA", GpuPipelineDispatch.compileLabelForExtension("cu"))
        assertEquals("Compile Shader to SPIR-V", GpuPipelineDispatch.compileLabelForExtension("glsl"))
        assertNull(GpuPipelineDispatch.compileLabelForExtension("spv"))
    }

    @Test
    fun `disassemble labels are artifact aware`() {
        assertEquals("Show Disassembly (SASS/PTX)", GpuPipelineDispatch.disassembleLabelForExtension("cu"))
        assertEquals("Disassemble SPIR-V", GpuPipelineDispatch.disassembleLabelForExtension("spv"))
        assertNull(GpuPipelineDispatch.disassembleLabelForExtension("glsl"))
        assertNull(GpuPipelineDispatch.disassembleLabelForExtension("txt"))
    }
}
