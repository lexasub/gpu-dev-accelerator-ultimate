/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CudaFocusDerivationTest {

    private val device = CudaDeviceInfo(
        index = 0,
        pciBusId = "0000:01:00.0",
        name = "A100",
        description = "Tesla A100",
        smType = "sm_80",
        smCount = 108,
        warpsPerSm = 64,
        lanesPerWarp = 32,
        focused = true
    )

    private val kernel = CudaKernelInfo(
        index = 1,
        parent = null,
        device = 0,
        grid = 2,
        status = "Active",
        smMask = "0x01",
        gridDim = CudaDim3(4),
        blockDim = CudaDim3(128),
        name = "vectorAdd",
        focused = true
    )

    private val block = CudaBlockInfo(
        blockIdx = CudaDim3(2, 0, 0),
        kernel = 1,
        state = "Active",
        device = 0,
        sm = 3,
        focused = true
    )

    private val warp = CudaWarpInfo(
        index = 5,
        device = 0,
        sm = 3,
        activeLanesMask = "0xffffffff",
        divergentLanesMask = "0x0",
        pc = "0x1234",
        kernel = 1,
        blockIdx = CudaDim3(2, 0, 0),
        focused = true
    )

    private val lane = CudaLaneInfo(
        index = 7,
        device = 0,
        sm = 3,
        warp = 5,
        state = "Active",
        pc = "0x1234",
        threadIdx = CudaDim3(7, 0, 0),
        focused = true
    )

    private val thread = CudaThreadInfo(
        kernel = 1,
        blockIdx = CudaDim3(2, 0, 0),
        threadIdx = CudaDim3(9, 1, 0),
        device = 0,
        sm = 3,
        warp = 5,
        lane = 9,
        focused = true
    )

    @Test
    fun `a focused thread of a kernel frame wins with software and hardware coordinates`() {
        val snapshot = CudaFocusSnapshot(
            devices = listOf(device),
            kernels = listOf(kernel),
            blocks = listOf(block),
            warps = listOf(warp),
            lanes = listOf(lane),
            threads = listOf(thread),
            frames = listOf(CudaStackFrame(level = 0, function = "vectorAdd", file = "vectorAdd.cu", line = 9)),
            selectedFrame = 0
        )

        val focus = CudaFocusDerivation.derive(snapshot)

        assertEquals(
            CudaFocusPath(
                kernel = 1,
                block = CudaDim3(2, 0, 0),
                thread = CudaDim3(9, 1, 0),
                device = 0,
                sm = 3,
                warp = 5,
                lane = 9
            ),
            focus
        )
        assertEquals(
            "kernel 1, block (2,0,0), thread (9,1,0), device 0, sm 3, warp 5, lane 9",
            focus.describe()
        )
    }

    @Test
    fun `a focused lane beats warp block and kernel and keeps no block`() {
        val snapshot = CudaFocusSnapshot(
            devices = listOf(device),
            kernels = listOf(kernel),
            blocks = listOf(block),
            warps = listOf(warp),
            lanes = listOf(lane),
            threads = emptyList()
        )

        val focus = CudaFocusDerivation.derive(snapshot)

        assertNull(focus.kernel)
        assertNull(focus.block)
        assertEquals(CudaDim3(7, 0, 0), focus.thread)
        assertEquals(0, focus.device)
        assertEquals(3, focus.sm)
        assertEquals(5, focus.warp)
        assertEquals(7, focus.lane)
        assertEquals("thread (7,0,0), device 0, sm 3, warp 5, lane 7", focus.describe())
    }

    @Test
    fun `a focused warp keeps its kernel block and warp but no thread or lane`() {
        val snapshot = CudaFocusSnapshot(
            kernels = listOf(kernel),
            blocks = listOf(block),
            warps = listOf(warp),
            lanes = listOf(lane.copy(focused = false)),
            threads = listOf(thread.copy(focused = false))
        )

        val focus = CudaFocusDerivation.derive(snapshot)

        assertEquals(1, focus.kernel)
        assertEquals(CudaDim3(2, 0, 0), focus.block)
        assertNull(focus.thread)
        assertEquals(0, focus.device)
        assertEquals(3, focus.sm)
        assertEquals(5, focus.warp)
        assertNull(focus.lane)
        assertEquals("kernel 1, block (2,0,0), device 0, sm 3, warp 5", focus.describe())
    }

    @Test
    fun `a focused block reports the kernel block and sm coordinates`() {
        val snapshot = CudaFocusSnapshot(
            kernels = listOf(kernel),
            blocks = listOf(block),
            warps = listOf(warp.copy(focused = false)),
            lanes = listOf(lane.copy(focused = false)),
            threads = listOf(thread.copy(focused = false))
        )

        val focus = CudaFocusDerivation.derive(snapshot)

        assertEquals(1, focus.kernel)
        assertEquals(CudaDim3(2, 0, 0), focus.block)
        assertNull(focus.thread)
        assertEquals(0, focus.device)
        assertEquals(3, focus.sm)
        assertNull(focus.warp)
        assertNull(focus.lane)
        assertEquals("kernel 1, block (2,0,0), device 0, sm 3", focus.describe())
    }

    @Test
    fun `kernel and device are the coarsest fallbacks`() {
        val kernelOnly = CudaFocusDerivation.derive(
            CudaFocusSnapshot(
                devices = listOf(device.copy(focused = false)),
                kernels = listOf(kernel),
                blocks = listOf(block.copy(focused = false)),
                warps = listOf(warp.copy(focused = false))
            )
        )
        val deviceOnly = CudaFocusDerivation.derive(
            CudaFocusSnapshot(
                devices = listOf(device),
                kernels = listOf(kernel.copy(focused = false))
            )
        )

        assertEquals(CudaFocusPath(kernel = 1, device = 0), kernelOnly)
        assertEquals("kernel 1, device 0", kernelOnly.describe())
        assertEquals(CudaFocusPath(device = 0), deviceOnly)
        assertEquals("device 0", deviceOnly.describe())
    }

    @Test
    fun `unstarred rows or an empty snapshot derive no focus text`() {
        val unstarred = CudaFocusDerivation.derive(
            CudaFocusSnapshot(
                devices = listOf(device.copy(focused = false)),
                kernels = listOf(kernel.copy(focused = false)),
                frames = listOf(
                    CudaStackFrame(level = 0, function = "vectorAdd", file = "vectorAdd.cu", line = 9),
                    CudaStackFrame(level = 1, function = "main", file = "main.cu", line = 3)
                ),
                selectedFrame = 1
            )
        )
        val empty = CudaFocusDerivation.derive(CudaFocusSnapshot())

        assertEquals(CudaFocusPath(), unstarred)
        assertTrue(unstarred.isEmpty)
        assertNull(unstarred.describe())
        assertEquals(CudaFocusPath(), empty)
        assertNull(empty.describe())
    }
}
