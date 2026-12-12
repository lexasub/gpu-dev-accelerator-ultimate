/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.analysis

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class OccupancyCalculatorTest {

    private val cc86 = OccupancyCalculator.PRESETS.first { it.computeCapability == "8.6" }
    private val cc80 = OccupancyCalculator.PRESETS.first { it.computeCapability == "8.0" }

    @Test
    fun `full occupancy on CC 8_6 with 256 threads and 32 regs`() {
        // 1536 threads/SM = 48 warps; 256-thread block = 8 warps → 6 blocks; regs allow 8
        val r = OccupancyCalculator.calculate(cc86, 256, 32, 0)
        assertEquals(6, r.activeBlocksPerSm)
        assertEquals(48, r.activeWarpsPerSm)
        assertEquals(1.0, r.occupancy, 1e-9)
    }

    @Test
    fun `register-limited kernel`() {
        // 64 regs * 256 threads = 16384 regs/block; 65536/16384 = 4 blocks = 32 warps of 48
        val r = OccupancyCalculator.calculate(cc86, 256, 64, 0)
        assertEquals(4, r.activeBlocksPerSm)
        assertEquals("registers", r.limitedBy)
        assertEquals(32.0 / 48.0, r.occupancy, 1e-9)
    }

    @Test
    fun `shared-memory-limited kernel`() {
        // 48 KiB per block on 100 KiB SM → 2 blocks
        val r = OccupancyCalculator.calculate(cc86, 256, 0, 48 * 1024)
        assertEquals(2, r.activeBlocksPerSm)
        assertEquals("shared memory", r.limitedBy)
    }

    @Test
    fun `block-count-limited small blocks`() {
        // 32-thread blocks on CC 8.0: warp limit would allow 64 blocks, hardware caps at 32
        val r = OccupancyCalculator.calculate(cc80, 32, 0, 0)
        assertEquals(32, r.activeBlocksPerSm)
        assertEquals("max blocks per SM", r.limitedBy)
        assertEquals(0.5, r.occupancy, 1e-9)
    }

    @Test
    fun `oversized block yields zero occupancy`() {
        val r = OccupancyCalculator.calculate(cc86, 2048, 0, 0)
        assertEquals(0.0, r.occupancy)
        assertEquals(0, r.activeBlocksPerSm)
    }

    @Test
    fun `non-multiple-of-warp threads round up`() {
        // 100 threads = 4 warps (rounded); 48/4 = 12 but block cap = 16 → 12 blocks
        val r = OccupancyCalculator.calculate(cc86, 100, 0, 0)
        assertEquals(12, r.activeBlocksPerSm)
        assertEquals(1.0, r.occupancy, 1e-9)
    }

    @Test
    fun `block needing more shared memory than SM has yields zero`() {
        val r = OccupancyCalculator.calculate(cc86, 256, 0, 200 * 1024)
        assertEquals(0, r.activeBlocksPerSm)
        assertEquals(0.0, r.occupancy)
    }

    @Test
    fun `blackwell RTX 50xx preset present with expected limits`() {
        val cc120 = OccupancyCalculator.PRESETS.first { it.computeCapability == "12.0" }
        assertEquals(1536, cc120.maxThreadsPerSm)
        assertEquals(24, cc120.maxBlocksPerSm)
        assertEquals(65536, cc120.registersPerSm)
        assertEquals(100 * 1024, cc120.sharedMemPerSmBytes)
    }

    @Test
    fun `register granularity rounds 33 regs up to the same allocation as 40`() {
        // 33 rounds up to 40 (granularity 8); 40 * 32 = 1280 regs/warp (multiple of 256).
        // CC 8.0: 8 warps/block * 1280 = 10240 regs/block → 65536/10240 = 6 blocks.
        // Without rounding, 33 regs would allow 7 blocks.
        val at33 = OccupancyCalculator.calculate(cc80, 256, 33, 0)
        val at40 = OccupancyCalculator.calculate(cc80, 256, 40, 0)
        assertEquals(6, at33.activeBlocksPerSm)
        assertEquals(6, at40.activeBlocksPerSm)
        assertEquals(at40.occupancy, at33.occupancy, 1e-9)
        assertEquals("registers", at33.limitedBy)
    }

    @Test
    fun `NVIDIA reference case CC 7_0 128 threads and 37 regs gives 12 blocks`() {
        // CUDA C++ Best Practices Guide, "Calculating Occupancy":
        // 37 regs → 40 with granularity 8 → 1280 regs/warp → 5120/block for 4 warps;
        // 65536/5120 = 12 blocks = 48/64 warps = 75%.
        val cc70 = OccupancyCalculator.PRESETS.first { it.computeCapability == "7.0" }
        val r = OccupancyCalculator.calculate(cc70, 128, 37, 0)
        assertEquals(12, r.activeBlocksPerSm)
        assertEquals(0.75, r.occupancy, 1e-9)
        assertEquals("registers", r.limitedBy)
    }

    @Test
    fun `register allocation unit rounds each warp up to 256 registers`() {
        val spec = OccupancyCalculator.DeviceSpec(
            label = "granularity unit test",
            computeCapability = "test",
            maxThreadsPerSm = 2048,
            maxBlocksPerSm = 32,
            registersPerSm = 1024,
            sharedMemPerSmBytes = 0,
            registerAllocationGranularity = 4,
            registerAllocationUnitSize = 256
        )
        // 4 regs/thread * 32 threads = 128, rounded up to one 256-register unit per warp.
        // 1024 / 256 = 4 blocks; without the unit rounding this would be 8.
        val r = OccupancyCalculator.calculate(spec, 32, 4, 0)
        assertEquals(4, r.activeBlocksPerSm)
        assertEquals("registers", r.limitedBy)
    }

    @Test
    fun `shared memory allocation granularity rounds odd block sizes`() {
        // 34133 bytes (48 KiB + 101) rounds up to 34176 (128-byte units) on CC 8.6.
        // Unrounded, three blocks would fit in 100 KiB; rounded, only two do.
        val r = OccupancyCalculator.calculate(cc86, 256, 0, 34133)
        assertEquals(2, r.activeBlocksPerSm)
        assertEquals("shared memory", r.limitedBy)
    }

    @Test
    fun `block over the per-block shared memory limit reports the device limit`() {
        // CC 8.6 allows at most 99 KiB per block, even though the SM has 100 KiB.
        val r = OccupancyCalculator.calculate(cc86, 256, 0, 100 * 1024)
        assertEquals(0, r.activeBlocksPerSm)
        assertTrue(r.limitedBy.contains("per block"))
        assertTrue(r.limitedBy.contains("101376"))
    }

    @Test
    fun `Jetson Orin CC 8_7 preset present with expected limits`() {
        val cc87 = OccupancyCalculator.PRESETS.first { it.computeCapability == "8.7" }
        assertEquals(1536, cc87.maxThreadsPerSm)
        assertEquals(16, cc87.maxBlocksPerSm)
        assertEquals(65536, cc87.registersPerSm)
        assertEquals(164 * 1024, cc87.sharedMemPerSmBytes)
        assertEquals(163 * 1024, cc87.maxSharedMemPerBlockBytes)
    }

    @Test
    fun `GB10 DGX Spark CC 12_1 preset present with expected limits`() {
        val cc121 = OccupancyCalculator.PRESETS.first { it.computeCapability == "12.1" }
        assertEquals(1536, cc121.maxThreadsPerSm)
        assertEquals(24, cc121.maxBlocksPerSm)
        assertEquals(65536, cc121.registersPerSm)
        assertEquals(100 * 1024, cc121.sharedMemPerSmBytes)
        assertEquals(99 * 1024, cc121.maxSharedMemPerBlockBytes)
    }

    @Test
    fun `preset is preselected from the configured arch`() {
        assertEquals(
            OccupancyCalculator.PRESETS.indexOfFirst { it.computeCapability == "12.0" },
            OccupancyCalculator.presetIndexForArch("sm_120")
        )
        assertEquals(
            OccupancyCalculator.PRESETS.indexOfFirst { it.computeCapability == "12.0" },
            OccupancyCalculator.presetIndexForArch("-arch=sm_120")
        )
        assertEquals(
            OccupancyCalculator.PRESETS.indexOfFirst { it.computeCapability == "12.1" },
            OccupancyCalculator.presetIndexForArch("sm_121")
        )
        assertEquals(
            OccupancyCalculator.PRESETS.indexOfFirst { it.computeCapability == "8.7" },
            OccupancyCalculator.presetIndexForArch("sm_87")
        )
        assertEquals(
            OccupancyCalculator.PRESETS.indexOfFirst { it.computeCapability == "9.0" },
            OccupancyCalculator.presetIndexForArch("compute_90a")
        )
    }

    @Test
    fun `unknown or missing arch falls back to the first preset`() {
        // sm_88 is not a real compute capability — no preset may be invented for it.
        assertEquals(0, OccupancyCalculator.presetIndexForArch("sm_88"))
        assertEquals(0, OccupancyCalculator.presetIndexForArch("sm_103"))
        assertEquals(0, OccupancyCalculator.presetIndexForArch("native"))
        assertEquals(0, OccupancyCalculator.presetIndexForArch(""))
    }
}
