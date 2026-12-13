/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.languages.spirv.disasm

import com.gpudev.languages.spirv.SpirvCommandBuilder
import com.gpudev.languages.spirv.SpirvDisassemblyResult
import com.gpudev.hostkit.remote.ToolResult
import com.gpudev.toolchain.pipeline.DisassemblyTarget
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Fixtures under `spirv/disasm/` were produced by real tooling, not hand-written:
 * `glslc -fshader-stage=compute -O -o vector-add.spv vector-add.comp` (Arch package
 * `1:1.4.363.0`, reporting 2026.4), `spirv-val vector-add.spv` (clean), then
 * `spirv-dis vector-add.spv > vector-add.dis.spvasm` (SPIRV-Tools v2026.4).
 */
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
        assertEquals(
            setOf(
                DisassemblyTarget.SPIRV_ASM,
                DisassemblyTarget.VULKAN_ISA,
                DisassemblyTarget.AMD_ISA,
                DisassemblyTarget.NV_SHADER_ISA
            ),
            SpirvDisassemblyAdapters.supportedTargets()
        )
    }

    @Test
    fun `nvidia isa adapter is an explicit stub when no verifiable tool is present`() {
        val adapter = ExternalToolSpirvDisassemblyAdapter(
            target = DisassemblyTarget.NV_SHADER_ISA,
            candidateTools = emptyList(),
            unavailableDetail = "Vulkan SPIR-V cannot be turned into NVIDIA shader ISA with public " +
                "NVIDIA tooling: `nvdisasm` only disassembles CUDA Cubin/fatbin ELF and rejects `.spv`."
        )

        assertNull(adapter.detectAvailableTool { true })
        val message = adapter.unavailableMessage()
        assertTrue(message.startsWith("NVIDIA shader ISA disassembly is not available: ")) { message }
        assertTrue(message.contains("nvdisasm` only disassembles CUDA Cubin/fatbin ELF")) { message }
        assertTrue(message.contains("`.spv`")) { message }
    }

    @Test
    fun `amd isa adapter remains an explicit stub`() {
        val adapter = ExternalToolSpirvDisassemblyAdapter(
            target = DisassemblyTarget.AMD_ISA,
            candidateTools = emptyList(),
            unavailableDetail = "AMD-specific ISA disassembly is not wired (no verifiable AMD tool configured)."
        )

        assertNull(adapter.detectAvailableTool { false })
        assertTrue(adapter.unavailableMessage().contains("AMD ISA disassembly is not available"))
        assertTrue(adapter.unavailableMessage().contains("explicit stub") || adapter.unavailableMessage().contains("not wired"))
    }

    @Test
    fun `registry stub diagnostics explain every vendor isa target and point back to spirv-dis`() {
        val diagnostics = SpirvDisassemblyAdapters.stubDiagnostics()

        assertEquals(
            setOf(
                DisassemblyTarget.VULKAN_ISA,
                DisassemblyTarget.AMD_ISA,
                DisassemblyTarget.NV_SHADER_ISA
            ),
            diagnostics.keys
        )
        diagnostics.forEach { (target, message) ->
            assertTrue(message.startsWith("${target.label} disassembly is not available: ")) { message }
        }
        assertTrue(diagnostics.getValue(DisassemblyTarget.VULKAN_ISA).contains("spirv-dis"))
        assertTrue(diagnostics.getValue(DisassemblyTarget.AMD_ISA).contains("Radeon GPU Analyzer"))
        assertTrue(diagnostics.getValue(DisassemblyTarget.NV_SHADER_ISA).contains("nvdisasm"))
    }

    @Test
    fun `external adapter detects first available candidate`() {
        val adapter = ExternalToolSpirvDisassemblyAdapter(
            target = DisassemblyTarget.NV_SHADER_ISA,
            candidateTools = listOf(
                SpirvToolCandidate("missing-tool"),
                SpirvToolCandidate("nv-shader-dump"),
                SpirvToolCandidate("other")
            ),
            unavailableDetail = "not installed"
        )

        val detected = adapter.detectAvailableTool { it == "nv-shader-dump" }
        assertEquals("nv-shader-dump", detected)
        assertEquals(listOf("nv-shader-dump", "/tmp/shader.spv"), adapter.commandFor("nv-shader-dump", "/tmp/shader.spv"))
    }

    @Test
    fun `external adapter skips a same-named tool that fails the identity check`() {
        val adapter = ExternalToolSpirvDisassemblyAdapter(
            target = DisassemblyTarget.AMD_ISA,
            candidateTools = listOf(
                SpirvToolCandidate("rga", identityMarkers = listOf("Radeon GPU Analyzer")),
                SpirvToolCandidate("amdshader")
            ),
            unavailableDetail = "no verified AMD disassembler"
        )

        // `/usr/bin/rga` on the validation host was ripgrep-all: present by name, wrong product.
        val detected = adapter.detectAvailableTool(
            isAvailable = { true },
            isExpectedTool = { it.executable != "rga" }
        )
        assertEquals("amdshader", detected)
        assertNull(
            adapter.detectAvailableTool(isAvailable = { it == "rga" }, isExpectedTool = { false })
        )
    }

    @Test
    fun `tool identity markers match real version banners and reject look-alikes`() {
        val rgaMarkers = listOf("Radeon GPU Analyzer")
        val realRga = "RGA (Radeon GPU Analyzer) version 2.9\nCopyright (c) 2018-2024 AMD"
        val ripgrepAll = "ripgrep-all 0.10.10\nhttps://github.com/phiresky/ripgrep-all"

        assertTrue(versionOutputMatchesIdentity(rgaMarkers, realRga))
        assertFalse(versionOutputMatchesIdentity(rgaMarkers, ripgrepAll))
        assertFalse(versionOutputMatchesIdentity(rgaMarkers, " \n"))
        // Real SPIRV-Tools banner; matching is case-insensitive.
        assertTrue(
            versionOutputMatchesIdentity(
                listOf("spirv-tools", "Target: SPIR-V"),
                "SPIRV-Tools v2026.4 v2026.4.rc2-0-gef96ed763\nTarget: SPIR-V 1.5"
            )
        )
    }

    @Test
    fun `unavailable message appends install hints for probed candidates`() {
        val adapter = ExternalToolSpirvDisassemblyAdapter(
            target = DisassemblyTarget.AMD_ISA,
            candidateTools = listOf(
                SpirvToolCandidate("rga", installHint = "install Radeon GPU Analyzer"),
                SpirvToolCandidate("rga", installHint = "install Radeon GPU Analyzer")
            ),
            unavailableDetail = "no verified AMD disassembler."
        )

        val message = adapter.unavailableMessage()
        assertTrue(message.contains("no verified AMD disassembler.")) { message }
        assertTrue(message.contains("Install: install Radeon GPU Analyzer.")) { message }
        assertEquals(1, message.split("install Radeon GPU Analyzer").size - 1)
    }

    @Test
    fun `external adapter uses custom command builder when tool is present`() {
        val adapter = ExternalToolSpirvDisassemblyAdapter(
            target = DisassemblyTarget.AMD_ISA,
            candidateTools = listOf(SpirvToolCandidate("amdshader")),
            unavailableDetail = "not installed",
            commandBuilder = { tool, spv -> listOf(tool, "--disasm", spv) }
        )

        assertEquals("amdshader", adapter.detectAvailableTool { it == "amdshader" })
        assertEquals(listOf("amdshader", "--disasm", "/tmp/x.spv"), adapter.commandFor("amdshader", "/tmp/x.spv"))
    }

    @Test
    fun `spirv-dis is invoked on the artifact with no extra flags`() {
        val adapter = SpirvDisassemblyAdapters.adapterFor(DisassemblyTarget.SPIRV_ASM)
        assertTrue(adapter is SpirvAsmDisassemblyAdapter)
        assertEquals(
            listOf("/usr/bin/spirv-dis", "/src/build/spirv/vector-add.spv"),
            SpirvCommandBuilder.disassemble("/usr/bin/spirv-dis", "/src/build/spirv/vector-add.spv")
        )
    }

    @Test
    fun `real spirv-dis fixture matches what the console shows for a compute shader`() {
        val spvasm = fixture("vector-add.dis.spvasm")
        val shader = fixture("vector-add.comp")

        assertTrue(spvasm.startsWith("; SPIR-V\n")) { spvasm.take(40) }
        assertTrue(spvasm.contains("; Version: 1.0"))
        assertTrue(spvasm.contains("; Generator: Google Shaderc over Glslang; 11"))
        assertTrue(spvasm.contains("OpMemoryModel Logical GLSL450"))
        assertTrue(spvasm.contains("OpEntryPoint GLCompute %4 \"main\" %gl_GlobalInvocationID"))
        assertTrue(spvasm.contains("OpExecutionMode %4 LocalSize 64 1 1"))
        assertTrue(spvasm.trimEnd().endsWith("OpFunctionEnd"))
        assertTrue(shader.contains("layout(local_size_x = 64) in;"))
        assertTrue(shader.contains("c[i] = a[i] + b[i];"))

        // The adapter's result.text is stdout verbatim; this is exactly what SpirvDisassembleFlow prints.
        val result = SpirvDisassemblyResult(
            listOf("/usr/bin/spirv-dis", "/src/build/spirv/vector-add.spv"),
            ToolResult(0, spvasm, "", false)
        )
        assertEquals(spvasm, result.text)
    }

    @Test
    fun `real spirv-dis failure output is surfaced and yields no text`() {
        val stderr = "error: file size should be a multiple of 4; file 'bad.spv' corrupt"
        val result = SpirvDisassemblyResult(listOf("spirv-dis", "bad.spv"), ToolResult(1, "", stderr, false))

        assertNull(result.text)
        assertEquals(stderr, result.result.combined)
        assertFalse(result.result.success)
    }

    @Test
    fun `implemented targets remain honest`() {
        assertTrue(DisassemblyTarget.SPIRV_ASM.implemented)
        assertFalse(DisassemblyTarget.VULKAN_ISA.implemented)
        assertFalse(DisassemblyTarget.AMD_ISA.implemented)
        assertFalse(DisassemblyTarget.NV_SHADER_ISA.implemented)
    }

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResource("/spirv/disasm/$name")) { "missing fixture spirv/disasm/$name" }
            .readText()
}
