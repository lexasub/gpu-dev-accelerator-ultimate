/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.pipeline

import com.gpudev.toolchain.ToolDomain

/**
 * Kind of a GPU source or artifact that the toolchain can compile or disassemble.
 *
 * This is the pipeline-level classification (what the file *is*), not the execution transport's
 * [com.gpudev.toolchain.exec.ToolArtifactKind] (how a file is carried to a command).
 */
enum class SourceArtifactKind(
    val label: String,
    val domain: ToolDomain?,
    val extensions: Set<String> = emptySet()
) {
    CUDA_SOURCE("CUDA source", ToolDomain.CUDA, setOf("cu")),
    /** GLSL/HLSL shader source; concrete stage is resolved by ShaderFiles. */
    SHADER_SOURCE("Shader source", ToolDomain.VULKAN, setOf("vert", "frag", "comp", "geom", "tesc", "tese", "glsl", "hlsl")),
    SPIRV_BINARY("SPIR-V binary", ToolDomain.VULKAN, setOf("spv")),
    CUBIN_BINARY("CUDA cubin", ToolDomain.CUDA, setOf("cubin")),
    PTX_TEXT("PTX", ToolDomain.CUDA, setOf("ptx"));

    val isCompilableSource: Boolean get() = this == CUDA_SOURCE || this == SHADER_SOURCE

    companion object {
        fun fromExtension(extension: String?): SourceArtifactKind? {
            val ext = extension?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
            return values().firstOrNull { ext in it.extensions }
        }

        /** All extension-based kinds except shader sources (which need content-aware stage detection). */
        fun fromExtensionExact(extension: String?): SourceArtifactKind? = fromExtension(extension)
    }
}
