/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.pipeline

import com.gpudev.toolchain.ToolDomain

/**
 * A disassembly/IR view that can be produced from a GPU artifact.
 *
 * Implemented targets drive real actions today; placeholder targets are explicit extension points
 * for future Vulkan ISA disassembly backends (AMD/NVIDIA) without changing action IDs or behavior.
 */
enum class DisassemblyTarget(
    val label: String,
    val domain: ToolDomain,
    /** The artifact kind this target is produced from / disassembles. */
    val inputKind: SourceArtifactKind,
    /** Human-facing name used in console/action titles. */
    val displayName: String = label
) {
    PTX("PTX", ToolDomain.CUDA, SourceArtifactKind.CUDA_SOURCE, "PTX"),
    SASS("SASS", ToolDomain.CUDA, SourceArtifactKind.CUDA_SOURCE, "SASS"),
    SPIRV_ASM("SPIR-V assembly", ToolDomain.VULKAN, SourceArtifactKind.SPIRV_BINARY, "SPIR-V disassembly"),

    // Extension points: Vulkan ISA disassembly (not wired to an action/tool yet).
    VULKAN_ISA("Vulkan ISA", ToolDomain.VULKAN, SourceArtifactKind.SPIRV_BINARY, "Vulkan ISA"),
    AMD_ISA("AMD ISA", ToolDomain.VULKAN, SourceArtifactKind.SPIRV_BINARY, "AMD ISA"),
    NV_SHADER_ISA("NVIDIA shader ISA", ToolDomain.VULKAN, SourceArtifactKind.SPIRV_BINARY, "NVIDIA shader ISA");

    /** True when the plugin can produce this target today. */
    val implemented: Boolean
        get() = when (this) {
            PTX, SASS, SPIRV_ASM -> true
            VULKAN_ISA, AMD_ISA, NV_SHADER_ISA -> false
        }

    companion object {
        fun implementedTargets(): List<DisassemblyTarget> = values().filter { it.implemented }

        fun forInput(kind: SourceArtifactKind): List<DisassemblyTarget> =
            values().filter { it.inputKind == kind }

        fun implementedForInput(kind: SourceArtifactKind): List<DisassemblyTarget> =
            values().filter { it.implemented && it.inputKind == kind }

        /**
         * Default disassembly target for a disassemblable artifact extension, if any.
         *
         * Returns null when there is no implemented target or when the choice is ambiguous
         * (e.g. CUDA source can produce PTX or SASS depending on the flow).
         */
        fun defaultForExtension(extension: String?): DisassemblyTarget? {
            val kind = SourceArtifactKind.fromExtension(extension) ?: return null
            val targets = implementedForInput(kind)
            return targets.singleOrNull()
        }
    }
}
