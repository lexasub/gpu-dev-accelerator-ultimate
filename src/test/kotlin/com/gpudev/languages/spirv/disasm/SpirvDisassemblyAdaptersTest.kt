/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.languages.spirv.disasm

import com.gpudev.toolchain.pipeline.DisassemblyTarget
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SpirvDisassemblyAdaptersTest {

    @Test
    fun `registry exposes adapters for spirv binary targets`() {
        val spirvAsm = SpirvDisassemblyAdapters.adapterFor(DisassemblyTarget.SPIRV_ASM)
        val vulkanIsa = SpirvDisassemblyAdapters.adapterFor(DisassemblyTarget.VULKAN_ISA)
        val amdIsa = SpirvDisassemblyAdapters.adapterFor(DisassemblyTarget.AMD_ISA)
        val nvIsa = SpirvDisassemblyAdapters.adapterFor(DisassemblyTarget.NV_SHADER_ISA)

        assertEquals(DisassemblyTarget.SPIRV_ASM, spirvAsm?.target)
        assertEquals(DisassemblyTarget.VULKAN_ISA, vulkanIsa?.target)
        assertEquals(DisassemblyTarget.AMD_ISA, amdIsa?.target)
        assertEquals(DisassemblyTarget.NV_SHADER_ISA, nvIsa?.target)
        assertNull(SpirvDisassemblyAdapters.adapterFor(DisassemblyTarget.PTX))
        assertNull(SpirvDisassemblyAdapters.adapterFor(DisassemblyTarget.SASS))
    }

    @Test
    fun `nvidia isa adapter is an explicit stub when no verifiable tool is present`() {
        val adapter = ExternalToolSpirvDisassemblyAdapter(
            target = DisassemblyTarget.NV_SHADER_ISA,
            candidateTools = emptyList(),
            unavailableDetail = "no supported NVIDIA Vulkan shader ISA CLI tool was found. " +
                "`nvdisasm` disassembles CUDA cubin/SASS, not Vulkan SPIR-V."
        )

        assertNull(adapter.detectTool { true })
        val message = adapter.unavailableMessage()
        assertTrue(message.contains("NVIDIA shader ISA disassembly is not available")) { message }
        assertTrue(message.contains("nvdisasm` disassembles CUDA cubin/SASS, not Vulkan SPIR-V")) { message }
    }

    @Test
    fun `amd isa adapter remains an explicit stub`() {
        val adapter = ExternalToolSpirvDisassemblyAdapter(
            target = DisassemblyTarget.AMD_ISA,
            candidateTools = emptyList(),
            unavailableDetail = "AMD-specific ISA disassembly is not wired (no verifiable AMD tool configured)."
        )

        assertNull(adapter.detectTool { false })
        assertTrue(adapter.unavailableMessage().contains("AMD ISA disassembly is not available"))
        assertTrue(adapter.unavailableMessage().contains("explicit stub") || adapter.unavailableMessage().contains("not wired"))
    }

    @Test
    fun `external adapter detects first available candidate`() {
        val adapter = ExternalToolSpirvDisassemblyAdapter(
            target = DisassemblyTarget.NV_SHADER_ISA,
            candidateTools = listOf("missing-tool", "nv-shader-dump", "other"),
            unavailableDetail = "not installed"
        )

        val detected = adapter.detectTool { it == "nv-shader-dump" }
        assertEquals("nv-shader-dump", detected)
        assertEquals(listOf("nv-shader-dump", "/tmp/shader.spv"), adapter.commandFor("nv-shader-dump", "/tmp/shader.spv"))
    }

    @Test
    fun `external adapter uses custom command builder when tool is present`() {
        val adapter = ExternalToolSpirvDisassemblyAdapter(
            target = DisassemblyTarget.AMD_ISA,
            candidateTools = listOf("amdshader"),
            unavailableDetail = "not installed",
            commandBuilder = { tool, spv -> listOf(tool, "--disasm", spv) }
        )

        assertEquals("amdshader", adapter.detectTool { it == "amdshader" })
        assertEquals(listOf("amdshader", "--disasm", "/tmp/x.spv"), adapter.commandFor("amdshader", "/tmp/x.spv"))
    }

    @Test
    fun `implemented targets remain honest`() {
        assertTrue(DisassemblyTarget.SPIRV_ASM.implemented)
        assertFalse(DisassemblyTarget.VULKAN_ISA.implemented)
        assertFalse(DisassemblyTarget.AMD_ISA.implemented)
        assertFalse(DisassemblyTarget.NV_SHADER_ISA.implemented)
    }
}
