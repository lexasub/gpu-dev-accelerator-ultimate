/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

/**
 * Collects the seven cuda-gdb tables plus the MI stack/variable results of one refresh into a
 * [CudaFocusSnapshot].
 *
 * A failing command (for example `info cuda blocks` while no kernel is in focus) only adds a
 * warning; the remaining tables are kept so the panel can still show whatever cuda-gdb knows. When
 * the debugger is plain gdb, the first `Undefined info command` marks CUDA unavailable and the
 * following CUDA rejections are folded into one warning instead of flooding the status line.
 */
@Suppress("TooManyFunctions")
internal class CudaSnapshotAssembler {

    private var devices: List<CudaDeviceInfo> = emptyList()
    private var kernels: List<CudaKernelInfo> = emptyList()
    private var blocks: List<CudaBlockInfo> = emptyList()
    private var warps: List<CudaWarpInfo> = emptyList()
    private var lanes: List<CudaLaneInfo> = emptyList()
    private var threads: List<CudaThreadInfo> = emptyList()
    private var explicitFocus: CudaFocusPath? = null
    private var focus: CudaFocusPath = CudaFocusPath()

    private var frames: List<CudaStackFrame> = emptyList()
    private var selectedFrame: Int? = null
    private var variablesByFrame: Map<Int, List<CudaVariable>> = emptyMap()
    private var expansions: Map<String, List<CudaVariable>> = emptyMap()
    private var registers: List<CudaRegister> = emptyList()
    private var cudaAvailable = true

    private val warnings = mutableListOf<String>()

    fun accept(kind: CudaInfoKind, text: String) {
        when (kind) {
            CudaInfoKind.DEVICES -> devices = CudaMiInfoParser.parseDevices(text)
            CudaInfoKind.KERNELS -> kernels = CudaMiInfoParser.parseKernels(text)
            CudaInfoKind.BLOCKS -> blocks = CudaMiInfoParser.parseBlocks(text)
            CudaInfoKind.WARPS -> warps = CudaMiInfoParser.parseWarps(text)
            CudaInfoKind.LANES -> lanes = CudaMiInfoParser.parseLanes(text)
            CudaInfoKind.THREADS -> threads = CudaMiInfoParser.parseThreads(text)
            CudaInfoKind.FOCUS -> explicitFocus = CudaFocusParser.parse(text) ?: explicitFocus
        }
        focus = explicitFocus ?: deriveFocus()
    }

    /** Applies a focus parsed from the structured `CudaFocus=` field of a `*stopped` record. */
    fun acceptFocus(path: CudaFocusPath) {
        explicitFocus = path
        focus = path
    }

    fun acceptFrames(body: String) {
        frames = CudaMiStackParser.parseFrames(body)
        selectedFrame = when {
            frames.isEmpty() -> null
            selectedFrame != null && frames.any { it.level == selectedFrame } -> selectedFrame
            else -> frames.first().level
        }
        variablesByFrame = emptyMap()
        expansions = emptyMap()
    }

    fun selectFrame(level: Int) {
        if (frames.any { it.level == level }) selectedFrame = level
    }

    val selectedLevel: Int?
        get() = selectedFrame

    fun acceptVariables(level: Int, body: String) {
        variablesByFrame = variablesByFrame + (level to CudaMiStackParser.parseVariables(body))
        expansions = emptyMap()
        selectedFrame = level
    }

    fun acceptRegisters(text: String) {
        registers = CudaRegisterParser.parse(text)
    }

    /** Applies a `-var-create` result to the matching top-level variable, returning the handle. */
    fun acceptVarObject(level: Int, expression: String, body: String): CudaVarObject? {
        val created = CudaMiStackParser.parseVarCreate(body) ?: return null
        variablesByFrame[level]?.let { current ->
            variablesByFrame = variablesByFrame + (level to current.map { variable ->
                if (variable.name != expression) {
                    variable
                } else {
                    variable.copy(
                        value = variable.value.ifBlank { created.value },
                        type = variable.type.ifBlank { created.type },
                        varObj = created.name,
                        expandable = variable.expandable || created.numChildren > 0
                    )
                }
            })
        }
        return created
    }

    /**
     * Applies a `-var-list-children --all-values` result.
     *
     * Returns the synthetic access-specifier handle (`var1.public`) when gdb wrapped the real
     * members, so the session can request one more level and the tree can flatten it.
     */
    fun acceptVarChildren(varObj: String, body: String): String? {
        val parsed = CudaMiStackParser.parseVarChildren(body) ?: return null
        expansions = expansions + (varObj to parsed.children)
        return parsed.children.singleOrNull()
            ?.takeIf { it.isAccessSpecifier && it.varObj.isNotBlank() && it.expandable }
            ?.varObj
    }

    fun forgetVariables() {
        variablesByFrame = emptyMap()
        expansions = emptyMap()
    }

    fun forgetRegisters() {
        registers = emptyList()
    }

    fun reject(kind: CudaInfoKind, message: String) {
        if (kind == CudaInfoKind.FOCUS) return
        if (!cudaAvailable) return
        val lower = message.lowercase()
        if (CUDA_MISSING_MARKERS.any { lower.contains(it) }) {
            cudaAvailable = false
            warnings += "CUDA commands unavailable: $message"
            return
        }
        warnings += "${kind.consoleCommand}: $message"
    }

    fun reset() {
        devices = emptyList()
        kernels = emptyList()
        blocks = emptyList()
        warps = emptyList()
        lanes = emptyList()
        threads = emptyList()
        explicitFocus = null
        focus = CudaFocusPath()
        frames = emptyList()
        selectedFrame = null
        variablesByFrame = emptyMap()
        expansions = emptyMap()
        registers = emptyList()
        cudaAvailable = true
        warnings.clear()
    }

    fun build(): CudaFocusSnapshot = CudaFocusSnapshot(
        devices = devices,
        kernels = kernels,
        blocks = blocks,
        warps = warps,
        lanes = lanes,
        threads = threads,
        focus = focus,
        frames = frames,
        selectedFrame = selectedFrame,
        variables = selectedVariables(),
        registers = registers,
        cudaAvailable = cudaAvailable,
        warnings = warnings.toList()
    )

    private fun deriveFocus(): CudaFocusPath = CudaFocusDerivation.derive(
        CudaFocusSnapshot(
            devices = devices,
            kernels = kernels,
            blocks = blocks,
            warps = warps,
            lanes = lanes,
            threads = threads
        )
    )

    private fun selectedVariables(): List<CudaVariable> {
        val level = selectedFrame ?: return emptyList()
        return variablesByFrame[level].orEmpty().map(::attachExpansions)
    }

    private fun attachExpansions(variable: CudaVariable): CudaVariable {
        val children = expansions[variable.varObj] ?: variable.children
        val flattened = children.flatMap { child ->
            val nested = expansions[child.varObj]
            if (child.isAccessSpecifier && nested != null) nested else listOf(child)
        }
        return if (flattened.isEmpty()) variable else variable.copy(children = flattened.map(::attachExpansions))
    }

    private companion object {
        private val CUDA_MISSING_MARKERS = listOf(
            "undefined info command",
            "not a gdb command",
            "undefined command: \"cuda"
        )
    }
}
