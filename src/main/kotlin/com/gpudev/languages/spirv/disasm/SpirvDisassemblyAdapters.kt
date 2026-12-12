/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.languages.spirv.disasm

import com.gpudev.languages.spirv.SpirvDisassemblyResult
import com.gpudev.toolchain.exec.ToolResult
import com.gpudev.toolchain.pipeline.DisassemblyTarget

/**
 * Registry of SPIR-V binary disassembly adapters.
 *
 * Only [DisassemblyTarget.SPIRV_ASM] is implemented today. ISA targets are explicit extension
 * points: adapters are wired and detectable, but remain unavailable until a verifiable tool exists.
 */
internal object SpirvDisassemblyAdapters {

    const val DISASSEMBLE_ACTION_ID = "disassemble-spirv"

    // No public NVIDIA Linux CLI was found that disassembles Vulkan SPIR-V to NVIDIA shader ISA.
    // `nvdisasm` disassembles CUDA cubin/SASS only. The hook is real: add a verifiable tool name
    // here when one exists, and the adapter will detect it on the active toolchain PATH.
    private val NV_SHADER_ISA_CANDIDATES = emptyList<String>()

    // AMD ISA extraction is hardware/toolchain specific (e.g. driver/compiler pipelines); no
    // verifiable generic CLI adapter is wired in this environment.
    private val AMD_ISA_CANDIDATES = emptyList<String>()

    private val vulkanIsaStub = ExternalToolSpirvDisassemblyAdapter(
        target = DisassemblyTarget.VULKAN_ISA,
        candidateTools = emptyList(),
        unavailableDetail = "no generic Vulkan ISA disassembler is wired. Use SPIR-V assembly (spirv-dis) " +
            "or a vendor-specific ISA adapter when a verifiable tool is available."
    )

    private val amdIsaStub = ExternalToolSpirvDisassemblyAdapter(
        target = DisassemblyTarget.AMD_ISA,
        candidateTools = AMD_ISA_CANDIDATES,
        unavailableDetail = "AMD-specific ISA disassembly is not wired (no verifiable AMD tool configured). " +
            "This target remains an explicit stub until AMD tooling/hardware is available."
    )

    private val nvShaderIsaAdapter = ExternalToolSpirvDisassemblyAdapter(
        target = DisassemblyTarget.NV_SHADER_ISA,
        candidateTools = NV_SHADER_ISA_CANDIDATES,
        unavailableDetail = "no supported NVIDIA Vulkan shader ISA CLI tool was found. " +
            "`nvdisasm` disassembles CUDA cubin/SASS, not Vulkan SPIR-V. " +
            "Provide a verifiable NVIDIA Vulkan ISA disassembler on PATH to enable this adapter."
    )

    private val adapters: Map<DisassemblyTarget, SpirvBinaryDisassemblyAdapter> = listOf(
        SpirvAsmDisassemblyAdapter,
        vulkanIsaStub,
        amdIsaStub,
        nvShaderIsaAdapter
    ).associateBy { it.target }

    fun adapterFor(target: DisassemblyTarget): SpirvBinaryDisassemblyAdapter? = adapters[target]

    fun unsupportedTargetResult(target: DisassemblyTarget): SpirvDisassemblyResult = SpirvDisassemblyResult(
        emptyList(),
        ToolResult(-1, "", "${target.label} is not a SPIR-V binary disassembly target", false)
    )

    /** Targets that have a SPIR-V binary disassembly adapter (implemented or explicit stub). */
    fun supportedTargets(): Set<DisassemblyTarget> = adapters.keys
}
