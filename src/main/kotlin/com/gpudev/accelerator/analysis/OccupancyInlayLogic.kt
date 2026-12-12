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
 *  - registers are only known from an explicit two-argument
 *    `__launch_bounds__(maxThreadsPerBlock, minBlocksPerMultiprocessor)`, which is a real
 *    compiler-enforced register budget. Without it the hint says `occupancy needs regs`
 *    instead of inventing a number;
 *  - shared memory comes from static `__shared__` declarations (and a constant dynamic
 *    argument). If either cannot be sized, the hint says `occupancy needs smem size`.
 */
object OccupancyInlayLogic {

    data class Hint(val offset: Int, val text: String)

    const val NEEDS_REGISTERS = "occupancy needs regs"
    const val NEEDS_SHARED_MEMORY = "occupancy needs smem size"

    /** Inlay hints for every launch whose block size can be evaluated. */
    @Suppress("LoopWithTooManyJumpStatements", "CyclomaticComplexMethod")
    fun hints(parsed: CudaLaunchFacts.Parsed, device: OccupancyCalculator.DeviceSpec): List<Hint> {
        val hints = mutableListOf<Hint>()
        for (launch in parsed.launches) {
            val threads = launch.blockThreads ?: continue
            val offset = launch.launchEnd
            val registers = parsed.registerBudget(launch.kernelName, device)
            if (registers == null) {
                hints.add(Hint(offset, NEEDS_REGISTERS))
                continue
            }
            val kernel = parsed.findKernel(launch.kernelName)
            if (kernel == null) {
                hints.add(Hint(offset, NEEDS_SHARED_MEMORY))
                continue
            }
            val staticShared = parsed.sharedMemory(kernel)
            if (!staticShared.complete) {
                hints.add(Hint(offset, NEEDS_SHARED_MEMORY))
                continue
            }
            val dynamic = if (launch.hasDynamicArgument) launch.dynamicSharedBytes else 0L
            if (dynamic == null) {
                hints.add(Hint(offset, NEEDS_SHARED_MEMORY))
                continue
            }
            val shared = staticShared.bytes + dynamic
            if (shared > Int.MAX_VALUE) {
                hints.add(Hint(offset, NEEDS_SHARED_MEMORY))
                continue
            }
            hints.add(Hint(offset, describe(OccupancyCalculator.calculate(device, threads, registers, shared.toInt()))))
        }
        return hints
    }

    /** `~67% occ · regs limit` — rounded percentage plus the limiting resource. */
    fun describe(result: OccupancyCalculator.Result): String {
        val percent = Math.round(result.occupancy * 100).toInt()
        val prefix = if (percent == 0) "" else "~"
        return "$prefix$percent% occ · ${limitLabel(result.limitedBy)} limit"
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
