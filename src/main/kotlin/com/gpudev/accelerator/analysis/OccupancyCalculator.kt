/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.analysis

/**
 * Theoretical SM occupancy calculator — same model as NVIDIA's occupancy
 * spreadsheet, at warp granularity.
 *
 * Resource limits follow the CUDA C++ Programming Guide, "Device and Streaming
 * Multiprocessor (SM) Information per Compute Capability" and "Memory
 * Information per Compute Capability". Allocation granularities follow the
 * CUDA C++ Best Practices Guide, "Calculating Occupancy": registers are rounded
 * up to a per-thread granularity, then allocated per warp in units of 256
 * registers; shared memory is allocated per block in fixed-size units.
 */
object OccupancyCalculator {

    data class DeviceSpec(
        val label: String,
        val computeCapability: String,
        val maxThreadsPerSm: Int,
        val maxBlocksPerSm: Int,
        val registersPerSm: Int,
        val sharedMemPerSmBytes: Int,
        val maxThreadsPerBlock: Int = 1024,
        val warpSize: Int = 32,
        val maxSharedMemPerBlockBytes: Int = sharedMemPerSmBytes,
        val registerAllocationGranularity: Int = 8,
        val registerAllocationUnitSize: Int = 256,
        val sharedMemAllocationGranularityBytes: Int = 128
    )

    val PRESETS = listOf(
        DeviceSpec("Volta (V100) — CC 7.0", "7.0", 2048, 32, 65536, 96 * 1024, maxSharedMemPerBlockBytes = 96 * 1024),
        DeviceSpec("Turing (RTX 20xx, T4) — CC 7.5", "7.5", 1024, 16, 65536, 64 * 1024, maxSharedMemPerBlockBytes = 64 * 1024),
        DeviceSpec("Ampere (A100) — CC 8.0", "8.0", 2048, 32, 65536, 164 * 1024, maxSharedMemPerBlockBytes = 163 * 1024),
        DeviceSpec("Ampere (RTX 30xx) — CC 8.6", "8.6", 1536, 16, 65536, 100 * 1024, maxSharedMemPerBlockBytes = 99 * 1024),
        DeviceSpec("Jetson Orin (AGX/NX/Nano) — CC 8.7", "8.7", 1536, 16, 65536, 164 * 1024, maxSharedMemPerBlockBytes = 163 * 1024),
        DeviceSpec("Ada (RTX 40xx) — CC 8.9", "8.9", 1536, 24, 65536, 100 * 1024, maxSharedMemPerBlockBytes = 99 * 1024),
        DeviceSpec("Hopper (H100) — CC 9.0", "9.0", 2048, 32, 65536, 228 * 1024, maxSharedMemPerBlockBytes = 227 * 1024),
        DeviceSpec("Blackwell (B200/GB200) — CC 10.0", "10.0", 2048, 32, 65536, 228 * 1024, maxSharedMemPerBlockBytes = 227 * 1024),
        DeviceSpec("Blackwell (RTX 50xx) — CC 12.0", "12.0", 1536, 24, 65536, 100 * 1024, maxSharedMemPerBlockBytes = 99 * 1024),
        DeviceSpec("Blackwell (GB10 / DGX Spark) — CC 12.1", "12.1", 1536, 24, 65536, 100 * 1024, maxSharedMemPerBlockBytes = 99 * 1024)
    )

    data class Result(
        val activeBlocksPerSm: Int,
        val activeWarpsPerSm: Int,
        val maxWarpsPerSm: Int,
        val occupancy: Double,
        val limitedBy: String
    )

    /**
     * Maps a configured `-arch` value (e.g. `sm_120`, `compute_120a`) to the
     * matching preset, falling back to the first preset (Volta) when the
     * compute capability has no preset.
     */
    fun presetIndexForArch(arch: String): Int {
        val cc = computeCapabilityOf(arch) ?: return 0
        val index = PRESETS.indexOfFirst { it.computeCapability == cc }
        return if (index >= 0) index else 0
    }

    @Suppress("ReturnCount")
    fun computeCapabilityOf(arch: String): String? {
        val normalized = arch.trim().lowercase()
            .removePrefix("-arch=")
            .removePrefix("compute_")
            .removePrefix("sm_")
            .removeSuffix("a")
            .removeSuffix("f")
        if (normalized.isEmpty()) return null
        if (normalized.contains('.')) {
            val parts = normalized.split('.')
            if (parts.size != 2 || parts.any { it.isEmpty() || it.any { c -> !c.isDigit() } }) return null
            return "${parts[0].toInt()}.${parts[1].toInt()}"
        }
        if (normalized.any { !it.isDigit() }) return null
        if (normalized.length < 2) return null
        val major = normalized.dropLast(1).toInt()
        val minor = normalized.last().digitToInt()
        return "$major.$minor"
    }

    fun calculate(
        device: DeviceSpec,
        threadsPerBlock: Int,
        registersPerThread: Int,
        sharedMemPerBlockBytes: Int
    ): Result {
        require(threadsPerBlock > 0) { "threadsPerBlock must be positive" }
        val maxWarpsPerSm = device.maxThreadsPerSm / device.warpSize

        if (threadsPerBlock > device.maxThreadsPerBlock) {
            return Result(0, 0, maxWarpsPerSm, 0.0, "threads per block exceeds device limit (${device.maxThreadsPerBlock})")
        }
        if (sharedMemPerBlockBytes > device.maxSharedMemPerBlockBytes) {
            return Result(
                0, 0, maxWarpsPerSm, 0.0,
                "shared memory per block exceeds device limit (${device.maxSharedMemPerBlockBytes} bytes)"
            )
        }

        val warpsPerBlock = (threadsPerBlock + device.warpSize - 1) / device.warpSize
        val limits = mutableMapOf<String, Int>()
        limits["max warps per SM"] = maxWarpsPerSm / warpsPerBlock
        limits["max blocks per SM"] = device.maxBlocksPerSm
        if (registersPerThread > 0) {
            // Hardware rounds registers per thread up to the allocation granularity,
            // then allocates whole 256-register blocks per warp.
            val registersPerThreadRounded =
                roundUp(registersPerThread, device.registerAllocationGranularity)
            val registersPerWarp = roundUp(
                registersPerThreadRounded * device.warpSize,
                device.registerAllocationUnitSize
            )
            val regsPerBlock = registersPerWarp * warpsPerBlock
            limits["registers"] = if (regsPerBlock > device.registersPerSm) 0 else device.registersPerSm / regsPerBlock
        }
        if (sharedMemPerBlockBytes > 0) {
            val allocBlock = roundUp(sharedMemPerBlockBytes, device.sharedMemAllocationGranularityBytes)
            limits["shared memory"] =
                if (allocBlock > device.sharedMemPerSmBytes) 0
                else device.sharedMemPerSmBytes / allocBlock
        }

        val limiting = limits.minByOrNull { it.value }!!
        val activeBlocks = limiting.value
        val activeWarps = activeBlocks * warpsPerBlock
        return Result(
            activeBlocksPerSm = activeBlocks,
            activeWarpsPerSm = activeWarps,
            maxWarpsPerSm = maxWarpsPerSm,
            occupancy = activeWarps.toDouble() / maxWarpsPerSm,
            limitedBy = limiting.key
        )
    }

    private fun roundUp(value: Int, granularity: Int): Int =
        if (granularity <= 1) value else ((value + granularity - 1) / granularity) * granularity
}
