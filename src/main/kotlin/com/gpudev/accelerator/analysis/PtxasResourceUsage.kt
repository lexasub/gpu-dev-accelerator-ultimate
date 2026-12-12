/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.analysis

/**
 * Parses the resource-usage report that `ptxas` prints for `nvcc -Xptxas=-v` /
 * `nvcc --resource-usage`, and the equivalent `cuobjdump -res-usage` block.
 *
 * Only numbers the tools actually printed end up here. Every shape is matched independently and
 * anything unrecognised is skipped, so malformed or truncated output yields an empty (or partial)
 * list instead of throwing. The grep-friendly key is the demangled kernel name, because that is
 * the name a `<<<...>>>` launch writes in source.
 *
 * Supported shapes (spacing/tabs and quoted/unquoted names are all accepted):
 * ```
 * ptxas info    : Compiling entry function '_Z6kernelPf' for 'sm_86'
 * ptxas info    : Function properties for _Z6kernelPf
 *     0 bytes stack frame, 8 bytes spill stores, 4 bytes spill loads
 * ptxas info    : Used 32 registers, 384 bytes smem, 320 bytes cmem[0]
 *
 * Function _Z6kernelPf:
 *         REG:32 STACK:0 SHARED:384 LOCAL:0 CONSTANT[0]:320
 * ```
 */
object PtxasResourceUsage {

    /**
     * Resource usage of one compiled function.
     *
     * [functionName] is the name exactly as printed (`_Z6kernelPf`), [kernelName] is the
     * demangled source-level name (`kernel`). [staticSharedBytes] comes from `ptxas`; dynamic
     * shared memory is requested at launch time and is therefore only present when the tool
     * printed it explicitly. [spillStoresBytes]/[spillLoadsBytes]/[localBytes] stay `null` when
     * the tool did not report them.
     */
    data class KernelUsage(
        val functionName: String,
        val kernelName: String,
        val registersPerThread: Int,
        val staticSharedBytes: Long,
        val dynamicSharedBytes: Long? = null,
        val spillStoresBytes: Long? = null,
        val spillLoadsBytes: Long? = null,
        val localBytes: Long? = null,
        val architecture: String? = null
    )

    /** Every function with a reported register count, in first-seen order. */
    fun parse(output: String): List<KernelUsage> {
        if (output.isBlank()) return emptyList()
        return runCatching { parseUnsafe(output) }.getOrDefault(emptyList())
    }

    /** `_Z6kernelPf` -> `kernel`, `_ZN2ns6kernelEPf` -> `kernel`, plain names unchanged. */
    fun kernelName(functionName: String): String {
        val name = functionName.trim().removeSurrounding("'").removeSurrounding("\"")
        if (!name.startsWith("_Z")) return name
        val parts = mutableListOf<String>()
        var index = 2
        while (index < name.length) {
            val component = lengthPrefixedAt(name, index)
            if (component == null) {
                index++
                continue
            }
            if (component.first.isNotEmpty()) parts.add(component.first)
            index = component.second
        }
        return parts.lastOrNull() ?: name
    }

    /** One length-prefixed Itanium component at [index], or `null` when this position is not one. */
    private fun lengthPrefixedAt(name: String, index: Int): Pair<String, Int>? {
        var digitsEnd = index
        while (digitsEnd < name.length && name[digitsEnd].isDigit()) digitsEnd++
        if (digitsEnd == index) return null
        val length = name.substring(index, digitsEnd).toIntOrNull() ?: return null
        if (length <= 0) return null
        val end = digitsEnd + length
        if (end > name.length) return null
        val component = name.substring(digitsEnd, end)
        val isIdentifier = component.firstOrNull()?.let { it.isLetter() || it == '_' } ?: false
        return if (isIdentifier) component to end else "" to end
    }

    /** One `name: 32 regs, 384 B smem...` line per function, for the console/action report. */
    fun summary(usages: List<KernelUsage>): String = usages.joinToString("\n") { usage ->
        buildString {
            append(usage.kernelName)
            append(": ")
            append(usage.registersPerThread)
            append(" regs, ")
            append(usage.staticSharedBytes)
            append(" B smem")
            usage.dynamicSharedBytes?.takeIf { it > 0 }?.let { append(", $it B dynamic smem") }
            usage.spillStoresBytes?.takeIf { it > 0 }?.let { append(", $it B spill stores") }
            usage.spillLoadsBytes?.takeIf { it > 0 }?.let { append(", $it B spill loads") }
        }
    }

    private fun parseUnsafe(output: String): List<KernelUsage> {
        val state = ParseState()
        for (rawLine in output.lineSequence()) {
            val line = rawLine.trim()
            if (line.isNotEmpty()) consumeLine(state, line)
        }
        return state.build()
    }

    private fun consumeLine(state: ParseState, line: String) {
        when {
            consumeEntry(state, line) -> Unit
            consumeProperties(state, line) -> Unit
            consumeCounts(state, line) -> Unit
            consumeUsed(state, line) -> Unit
            consumeCuobjdump(state, line) -> Unit
            else -> consumeSpills(state, line)
        }
    }

    private fun consumeEntry(state: ParseState, line: String): Boolean {
        val entry = ENTRY.find(line) ?: return false
        val name = entry.groupValues[1]
        state.lastEntry = name
        state.lastProperties = null
        state.builder(name).architecture = entry.groupValues[2].takeIf { it.isNotBlank() }
        return true
    }

    private fun consumeProperties(state: ParseState, line: String): Boolean {
        val properties = FUNCTION_PROPERTIES.find(line) ?: return false
        val name = properties.groupValues[1]
        state.lastProperties = name
        state.builder(name)
        return true
    }

    private fun consumeCounts(state: ParseState, line: String): Boolean {
        val counts = PROPERTY_COUNTS.find(line) ?: return false
        val name = state.lastProperties ?: state.lastEntry ?: return true
        state.builder(name).apply {
            localBytes = counts.groupValues[1].toLongOrNull()
            spillStoresBytes = counts.groupValues[2].toLongOrNull()
            spillLoadsBytes = counts.groupValues[3].toLongOrNull()
        }
        return true
    }

    private fun consumeUsed(state: ParseState, line: String): Boolean {
        val used = USED.find(line) ?: return false
        val name = state.lastEntry ?: state.lastProperties
        if (name != null) {
            val tail = used.groupValues[2]
            state.builder(name).apply {
                registers = used.groupValues[1].toIntOrNull()
                staticSharedBytes = valueOf(tail, SMEM_VALUE) ?: staticSharedBytes
                dynamicSharedBytes = valueOf(tail, DYNAMIC_SMEM_VALUE) ?: dynamicSharedBytes
                localBytes = valueOf(tail, LMEM_VALUE) ?: localBytes
                valueOf(line, SPILL_STORES)?.let { spillStoresBytes = it }
                valueOf(line, SPILL_LOADS)?.let { spillLoadsBytes = it }
            }
        }
        return true
    }

    private fun consumeCuobjdump(state: ParseState, line: String): Boolean {
        val function = CUOBJ_FUNCTION.find(line)
        if (function != null) {
            state.cuobjdumpFunction = function.groupValues[1]
            return true
        }
        val name = state.cuobjdumpFunction ?: return false
        val registers = valueOf(line, CUOBJ_REGISTERS) ?: return false
        state.builder(name).apply {
            this.registers = registers.toInt()
            staticSharedBytes = valueOf(line, CUOBJ_SHARED) ?: staticSharedBytes
            localBytes = valueOf(line, CUOBJ_LOCAL) ?: localBytes
        }
        return true
    }

    private fun consumeSpills(state: ParseState, line: String) {
        val name = state.lastEntry ?: state.lastProperties ?: return
        valueOf(line, SPILL_STORES)?.let { state.builder(name).spillStoresBytes = it }
        valueOf(line, SPILL_LOADS)?.let { state.builder(name).spillLoadsBytes = it }
    }

    private class ParseState {
        private val builders = LinkedHashMap<String, UsageBuilder>()
        var lastEntry: String? = null
        var lastProperties: String? = null
        var cuobjdumpFunction: String? = null

        fun builder(name: String): UsageBuilder = builders.getOrPut(name) { UsageBuilder(name) }

        fun build(): List<KernelUsage> = builders.values.mapNotNull { it.build() }
    }

    private fun valueOf(text: String, pattern: Regex): Long? =
        pattern.find(text)?.groupValues?.get(1)?.toLongOrNull()

    private class UsageBuilder(private val functionName: String) {
        var registers: Int? = null
        var staticSharedBytes: Long = 0
        var dynamicSharedBytes: Long? = null
        var spillStoresBytes: Long? = null
        var spillLoadsBytes: Long? = null
        var localBytes: Long? = null
        var architecture: String? = null

        fun build(): KernelUsage? {
            val registerCount = registers ?: return null
            val kernelName = PtxasResourceUsage.kernelName(functionName)
            if (kernelName.isEmpty()) return null
            return KernelUsage(
                functionName = functionName,
                kernelName = kernelName,
                registersPerThread = registerCount,
                staticSharedBytes = staticSharedBytes,
                dynamicSharedBytes = dynamicSharedBytes,
                spillStoresBytes = spillStoresBytes,
                spillLoadsBytes = spillLoadsBytes,
                localBytes = localBytes,
                architecture = architecture
            )
        }
    }

    private val ENTRY = Regex(
        """Compiling\s+entry\s+function\s+'?([^'\s]+)'?(?:\s+for\s+'?([^'\s]+)'?)?""",
        RegexOption.IGNORE_CASE
    )
    private val FUNCTION_PROPERTIES = Regex(
        """Function\s+properties\s+for\s+'?([^'\s]+)'?""",
        RegexOption.IGNORE_CASE
    )
    private val PROPERTY_COUNTS = Regex(
        """(\d+)\s+bytes\s+stack\s+frame,\s*(\d+)\s+bytes\s+spill\s+stores,\s*(\d+)\s+bytes\s+spill\s+loads""",
        RegexOption.IGNORE_CASE
    )
    private val USED = Regex("""\bUsed\s+(\d+)\s+registers?\b(.*)$""", RegexOption.IGNORE_CASE)
    private val SMEM_VALUE = Regex("""(\d+)\s+bytes\s+smem\b""", RegexOption.IGNORE_CASE)
    private val DYNAMIC_SMEM_VALUE = Regex("""(\d+)\s+bytes\s+dynamic\s+smem\b""", RegexOption.IGNORE_CASE)
    private val LMEM_VALUE = Regex("""(\d+)\s+bytes\s+lmem\b""", RegexOption.IGNORE_CASE)
    private val SPILL_STORES = Regex("""spill\s+stores\s*:\s*(\d+)""", RegexOption.IGNORE_CASE)
    private val SPILL_LOADS = Regex("""spill\s+loads\s*:\s*(\d+)""", RegexOption.IGNORE_CASE)
    private val CUOBJ_FUNCTION = Regex("""^\s*Function\s*:?\s+'?([^'\s:]+)'?\s*:\s*$""", RegexOption.IGNORE_CASE)
    private val CUOBJ_REGISTERS = Regex("""\bREG:(\d+)""", RegexOption.IGNORE_CASE)
    private val CUOBJ_SHARED = Regex("""\bSHARED:(\d+)""", RegexOption.IGNORE_CASE)
    private val CUOBJ_LOCAL = Regex("""\bLOCAL:(\d+)""", RegexOption.IGNORE_CASE)
}
