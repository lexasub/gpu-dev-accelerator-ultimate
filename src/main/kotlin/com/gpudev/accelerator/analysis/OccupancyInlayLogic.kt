/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.analysis

/**
 * Pure computation behind the launch-site occupancy inlay.
 *
 * Honesty rules (intentionally explicit, because occupancy is easy to fake):
 *  - block dimensions must be constant-evaluable, otherwise no hint is shown at all;
 *  - registers prefer measured `ptxas` usage when the project cache has it, and only fall back to
 *    an explicit two-argument `__launch_bounds__(maxThreadsPerBlock, minBlocksPerMultiprocessor)`;
 *    without either the hint says `occupancy needs regs` instead of inventing a number;
 *  - shared memory prefers the measured `ptxas` static footprint, otherwise static `__shared__`
 *    declarations, plus a constant dynamic launch argument. If either cannot be sized, the hint
 *    says `occupancy needs smem size`.
 */
object OccupancyInlayLogic {

    data class Hint(val offset: Int, val text: String)

    const val NEEDS_REGISTERS = "occupancy needs regs"
    const val NEEDS_SHARED_MEMORY = "occupancy needs smem size"

    /**
     * Inlay hints for every launch whose block size can be evaluated.
     *
     * [usages] maps a source-level kernel name to resource usage measured by `ptxas`; when it has
     * an entry for the launch's kernel those numbers win over any `__launch_bounds__` inference.
     */
    @Suppress("LoopWithTooManyJumpStatements", "CyclomaticComplexMethod")
    fun hints(
        parsed: CudaLaunchFacts.Parsed,
        device: OccupancyCalculator.DeviceSpec,
        usages: Map<String, PtxasResourceUsage.KernelUsage> = emptyMap()
    ): List<Hint> {
        val hints = mutableListOf<Hint>()
        for (launch in parsed.launches) {
            val threads = launch.blockThreads ?: continue
            val offset = launch.launchEnd
            val measured = launch.kernelName?.let { usages[it] }
            val measuredRegisters = measured?.registersPerThread?.takeIf { it > 0 }
            val registers = measuredRegisters ?: parsed.registerBudget(launch.kernelName, device)
            if (registers == null) {
                hints.add(Hint(offset, NEEDS_REGISTERS))
                continue
            }
            val dynamic = if (!launch.hasDynamicArgument) 0L else launch.dynamicSharedBytes
            if (dynamic == null) {
                hints.add(Hint(offset, NEEDS_SHARED_MEMORY))
                continue
            }
            val staticShared = measured?.staticSharedBytes ?: declaredSharedMemory(parsed, launch.kernelName)
            if (staticShared == null) {
                hints.add(Hint(offset, NEEDS_SHARED_MEMORY))
                continue
            }
            val shared = staticShared + dynamic
            if (shared > Int.MAX_VALUE) {
                hints.add(Hint(offset, NEEDS_SHARED_MEMORY))
                continue
            }
            val result = OccupancyCalculator.calculate(device, threads, registers, shared.toInt())
            val text = if (measuredRegisters != null) {
                describeExact(result, measuredRegisters, shared)
            } else {
                describe(result)
            }
            hints.add(Hint(offset, text))
        }
        return hints
    }

    /** Complete static `__shared__` footprint of [kernelName], or `null` when it cannot be sized. */
    private fun declaredSharedMemory(parsed: CudaLaunchFacts.Parsed, kernelName: String?): Long? {
        val kernel = parsed.findKernel(kernelName) ?: return null
        val usage = parsed.sharedMemory(kernel)
        return if (usage.complete) usage.bytes else null
    }

    /** `~67% occ · regs limit` — rounded percentage plus the limiting resource (inferred input). */
    fun describe(result: OccupancyCalculator.Result): String {
        val percent = Math.round(result.occupancy * 100).toInt()
        val prefix = if (percent == 0) "" else "~"
        return "$prefix$percent% occ · ${limitLabel(result.limitedBy)} limit"
    }

    /**
     * `75% occ · 32 regs` — percentage from measured `ptxas` numbers, naming the input that got
     * there. The percentage is exact for the modelled device; only the display is rounded.
     */
    fun describeExact(
        result: OccupancyCalculator.Result,
        registersPerThread: Int,
        sharedBytes: Long
    ): String {
        val percent = Math.round(result.occupancy * 100).toInt()
        val resource = when {
            result.limitedBy == "registers" -> "$registersPerThread regs"
            result.limitedBy == "shared memory" -> "$sharedBytes B smem"
            result.limitedBy == "max warps per SM" -> "warp limit"
            result.limitedBy == "max blocks per SM" -> "block limit"
            result.limitedBy.startsWith("threads per block") -> "block size limit"
            result.limitedBy.startsWith("shared memory per block") -> "smem limit"
            else -> limitLabel(result.limitedBy) + " limit"
        }
        return "$percent% occ · $resource"
    }

    internal fun limitLabel(limitedBy: String): String = when {
        limitedBy == "registers" -> "regs"
        limitedBy == "shared memory" -> "smem"
        limitedBy == "max warps per SM" -> "warp"
        limitedBy == "max blocks per SM" -> "block"
        limitedBy.startsWith("threads per block") -> "block size"
        limitedBy.startsWith("shared memory per block") -> "smem"
        else -> limitedBy
    }
}
