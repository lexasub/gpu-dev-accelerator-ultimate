/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.pipeline

/**
 * Pure dispatch decisions for compile/disassemble actions.
 *
 * Keeps source/artifact kind decisions in one place so actions do not hardcode extensions and so
 * future disassembly targets (e.g. Vulkan AMD/NVIDIA ISA) have a single extension point.
 */
object GpuPipelineDispatch {

    fun sourceKindForExtension(extension: String?): SourceArtifactKind? =
        SourceArtifactKind.fromExtension(extension)

    fun isCudaSourceExtension(extension: String?): Boolean =
        sourceKindForExtension(extension) == SourceArtifactKind.CUDA_SOURCE

    fun isSpirvBinaryExtension(extension: String?): Boolean =
        sourceKindForExtension(extension) == SourceArtifactKind.SPIRV_BINARY

    /** Disassembly targets that can be produced from a file with [extension]. */
    fun disassemblyTargetsForExtension(extension: String?): List<DisassemblyTarget> {
        val kind = sourceKindForExtension(extension) ?: return emptyList()
        return DisassemblyTarget.forInput(kind)
    }

    fun implementedDisassemblyTargetsForExtension(extension: String?): List<DisassemblyTarget> {
        val kind = sourceKindForExtension(extension) ?: return emptyList()
        return DisassemblyTarget.implementedForInput(kind)
    }

    fun canDisassembleExtension(extension: String?): Boolean =
        implementedDisassemblyTargetsForExtension(extension).isNotEmpty()

    fun defaultDisassemblyTargetForExtension(extension: String?): DisassemblyTarget? =
        DisassemblyTarget.defaultForExtension(extension)

    /** Human label for a compile action over [kind], or null when the kind is not compilable. */
    fun compileLabel(kind: SourceArtifactKind): String? = when (kind) {
        SourceArtifactKind.CUDA_SOURCE -> "Compile CUDA"
        SourceArtifactKind.SHADER_SOURCE -> "Compile Shader to SPIR-V"
        SourceArtifactKind.SPIRV_BINARY, SourceArtifactKind.CUBIN_BINARY, SourceArtifactKind.PTX_TEXT -> null
    }
}
