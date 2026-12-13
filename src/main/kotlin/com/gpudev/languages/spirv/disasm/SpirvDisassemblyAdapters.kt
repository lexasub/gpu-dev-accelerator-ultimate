/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.languages.spirv.disasm

import com.gpudev.languages.spirv.SpirvDisassemblyResult
import com.gpudev.hostkit.remote.ToolResult
import com.gpudev.toolchain.pipeline.DisassemblyTarget

/**
 * Registry of SPIR-V binary disassembly adapters.
 *
 * Only [DisassemblyTarget.SPIRV_ASM] is implemented today. ISA targets are explicit extension
 * points: adapters are wired and detectable, but remain unavailable until a verifiable tool exists.
 * See `docs/spirv-isa-validation.md` for what was validated against real tools and why NV/AMD ISA
 * extraction from SPIR-V cannot be wired honestly yet.
 */
internal object SpirvDisassemblyAdapters {

    const val DISASSEMBLE_ACTION_ID = "disassemble-spirv"

    // Validated on a host with the CUDA toolkit: `nvdisasm` (NVIDIA CUDA disassembler) only reads
    // Cubin/fatbin ELF and rejects a `.spv` with "does not appear to be an Elf file". No public
    // NVIDIA CLI turns Vulkan SPIR-V into shader ISA, so no candidate is declared here. If one ever
    // exists, add it with identity markers and a command builder, and detection will do the rest.
    private val NV_SHADER_ISA_CANDIDATES: List<SpirvToolCandidate> = emptyList()

    // AMD ISA extraction needs Radeon GPU Analyzer (`rga`) or a driver pipeline dump, neither of
    // which is verified here. A same-named `rga` on PATH was `ripgrep-all` during validation, so any
    // future candidate must declare identity markers instead of trusting the executable name.
    private val AMD_ISA_CANDIDATES: List<SpirvToolCandidate> = emptyList()

    private val vulkanIsaStub = ExternalToolSpirvDisassemblyAdapter(
        target = DisassemblyTarget.VULKAN_ISA,
        candidateTools = emptyList(),
        unavailableDetail = "no portable Vulkan shader ISA disassembler exists. " +
            "Use SPIR-V assembly (spirv-dis) or a vendor-specific ISA adapter when a verifiable " +
            "tool is available."
    )

    private val amdIsaStub = ExternalToolSpirvDisassemblyAdapter(
        target = DisassemblyTarget.AMD_ISA,
        candidateTools = AMD_ISA_CANDIDATES,
        unavailableDetail = "AMD-specific ISA disassembly is not wired: it needs Radeon GPU " +
            "Analyzer (`rga`) or a driver pipeline dump, and no verified invocation is configured. " +
            "This target remains an explicit stub until AMD tooling/hardware is available."
    )

    private val nvShaderIsaAdapter = ExternalToolSpirvDisassemblyAdapter(
        target = DisassemblyTarget.NV_SHADER_ISA,
        candidateTools = NV_SHADER_ISA_CANDIDATES,
        unavailableDetail = "Vulkan SPIR-V cannot be turned into NVIDIA shader ISA with public " +
            "NVIDIA tooling: `nvdisasm` only disassembles CUDA Cubin/fatbin ELF and rejects `.spv`. " +
            "Provide a verifiable NVIDIA Vulkan ISA disassembler on PATH to enable this adapter."
    )

    private val vendorStubs = listOf(vulkanIsaStub, amdIsaStub, nvShaderIsaAdapter)

    private val adapters: Map<DisassemblyTarget, SpirvBinaryDisassemblyAdapter> = listOf(
        SpirvAsmDisassemblyAdapter,
        vulkanIsaStub,
        amdIsaStub,
        nvShaderIsaAdapter
    ).associateBy { it.target }

    /**
     * Why each vendor ISA target cannot run yet, keyed by target. Project-free, so toolchain
     * diagnostics and tests can explain the stub without resolving a project profile.
     */
    fun stubDiagnostics(): Map<DisassemblyTarget, String> =
        vendorStubs.associate { it.target to it.unavailableMessage() }

    fun adapterFor(target: DisassemblyTarget): SpirvBinaryDisassemblyAdapter? = adapters[target]

    fun unsupportedTargetResult(target: DisassemblyTarget): SpirvDisassemblyResult = SpirvDisassemblyResult(
        emptyList(),
        ToolResult(-1, "", "${target.label} is not a SPIR-V binary disassembly target", false)
    )

    /** Targets that have a SPIR-V binary disassembly adapter (implemented or explicit stub). */
    fun supportedTargets(): Set<DisassemblyTarget> = adapters.keys
}
