/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.languages.spirv.disasm

import com.gpudev.languages.spirv.SpirvDisassemblyResult
import com.gpudev.toolchain.pipeline.DisassemblyTarget
import com.intellij.openapi.project.Project

/**
 * Produces a human-readable disassembly from a SPIR-V binary (`.spv`).
 *
 * [DisassemblyTarget.SPIRV_ASM] is the only implemented target today. ISA targets (AMD/NVIDIA) are
 * extension points: adapters exist so wiring is real, but they report an explicit unavailable reason
 * until a verifiable tool is configured/detected on the host.
 */
internal interface SpirvBinaryDisassemblyAdapter {
    val target: DisassemblyTarget

    /**
     * Returns `null` when this adapter can attempt disassembly, or a human-readable reason when it
     * cannot (missing tool, unsupported target, etc.). Must not throw.
     */
    fun unavailableReason(project: Project, spvPath: String): String?

    fun disassemble(project: Project, spvPath: String): SpirvDisassemblyResult
}
