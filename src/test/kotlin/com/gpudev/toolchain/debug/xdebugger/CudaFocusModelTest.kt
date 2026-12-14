/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CudaFocusModelTest {

    private val device = CudaDeviceInfo(
        index = 0,
        pciBusId = "0000:01:00.0",
        name = "A100",
        description = "Tesla A100",
        smType = "sm_80",
        smCount = 108,
        warpsPerSm = 64,
        lanesPerWarp = 32
    )

    private fun kernelRow(focused: Boolean = false) = CudaKernelInfo(
        index = 3,
        parent = null,
        device = 0,
        grid = 2,
        status = "Active",
        smMask = "0x01",
        gridDim = CudaDim3(4),
        blockDim = CudaDim3(128),
        name = "vectorAdd",
        focused = focused
    )

    private fun blockRow(x: Int, focused: Boolean = false) = CudaBlockInfo(
        blockIdx = CudaDim3(x, 0, 0),
        kernel = 3,
        state = "Active",
        device = 0,
        sm = 1,
        focused = focused
    )

    private fun warpRow(index: Int, focused: Boolean = false) = CudaWarpInfo(
        index = index,
        device = 0,
        sm = 1,
        activeLanesMask = "0xffffffff",
        divergentLanesMask = "0x0",
        pc = "0x1234",
        kernel = 3,
        blockIdx = CudaDim3(2, 0, 0),
        focused = focused
    )

    private fun laneRow(index: Int, focused: Boolean = false) = CudaLaneInfo(
        index = index,
        device = 0,
        sm = 1,
        warp = 5,
        state = "Active",
        pc = "0x1234",
        threadIdx = CudaDim3(index, 0, 0),
        focused = focused
    )

    private fun threadRow(focused: Boolean = false) = CudaThreadInfo(
        kernel = 3,
        blockIdx = CudaDim3(2, 0, 0),
        threadIdx = CudaDim3(7, 0, 0),
        device = 0,
        sm = 1,
        warp = 5,
        lane = 7,
        focused = focused
    )

    @Test
    fun `a dim3 prints a compact tuple and defaults the unused dimensions`() {
        assertEquals("(4,1,1)", CudaDim3(4).tuple())
        assertEquals("(4,1,1)", CudaDim3(4).toString())
        assertEquals("(2,3,4)", CudaDim3(2, 3, 4).tuple())
    }

    @Test
    fun `a dim3 parses the tuple forms cuda-gdb prints`() {
        assertEquals(CudaDim3(2, 3, 4), CudaDim3.parse("(2,3,4)"))
        assertEquals(CudaDim3(2, 3, 4), CudaDim3.parse("  ( 2 , 3 , 4 )  "))
        assertEquals(CudaDim3(2, 3, 4), CudaDim3.parse("block (2,3,4) is active"))
        assertEquals(CudaDim3(0, 0, 0), CudaDim3.parse("(0,0,0)"))
        // The pattern consumes the first complete triple and ignores whatever follows it.
        assertEquals(CudaDim3(2, 3, 4), CudaDim3.parse("(2,3,4,5)"))
    }

    @Test
    fun `a dim3 rejects text without a complete numeric triple`() {
        assertNull(CudaDim3.parse(""))
        assertNull(CudaDim3.parse("2,3,4"))
        assertNull(CudaDim3.parse("(2,3)"))
        assertNull(CudaDim3.parse("(a,3,4)"))
        assertNull(CudaDim3.parse("(-2,3,4)"))
        assertNull(CudaDim3.parse("(2,,4)"))
    }

    @Test
    fun `a dim3 reads three groups out of a larger match`() {
        val prefixed = Regex("""kernel (\d+) block (\d+),(\d+),(\d+)""")
            .find("kernel 7 block 2,3,4")
        val bare = Regex("""(\d+) (\d+) (\d+)""").find("7 2 3")

        assertEquals(CudaDim3(2, 3, 4), CudaDim3.fromGroups(prefixed!!, 2))
        assertEquals(CudaDim3(7, 2, 3), CudaDim3.fromGroups(bare!!, 1))
    }

    @Test
    fun `fromGroups returns null when group range is out of bounds`() {
        val match = Regex("""(\d+) (\d+) (\d+)""").find("7 2 3")!!

        assertNull(CudaDim3.fromGroups(match, -1))
        assertNull(CudaDim3.fromGroups(match, 2))
    }

    @Test
    fun `the default focus path is empty and has no text`() {
        val path = CudaFocusPath()

        assertTrue(path.isEmpty)
        assertNull(path.describe())
    }

    @Test
    fun `every single focus coordinate makes the path non-empty`() {
        val described = mapOf(
            CudaFocusPath(kernel = 1) to "kernel 1",
            CudaFocusPath(block = CudaDim3(2, 0, 0)) to "block (2,0,0)",
            CudaFocusPath(thread = CudaDim3(9, 1, 0)) to "thread (9,1,0)",
            CudaFocusPath(device = 0) to "device 0",
            CudaFocusPath(sm = 1) to "sm 1",
            CudaFocusPath(warp = 5) to "warp 5",
            CudaFocusPath(lane = 7) to "lane 7"
        )

        described.forEach { (path, text) ->
            assertFalse(path.isEmpty, text)
            assertEquals(text, path.describe())
        }
    }

    @Test
    fun `describe lists software coordinates before hardware ones`() {
        val full = CudaFocusPath(
            kernel = 1,
            block = CudaDim3(2, 0, 0),
            thread = CudaDim3(9, 1, 0),
            device = 0,
            sm = 3,
            warp = 5,
            lane = 9
        )

        assertEquals(
            "kernel 1, block (2,0,0), thread (9,1,0), device 0, sm 3, warp 5, lane 9",
            full.describe()
        )
    }

    @Test
    fun `describe keeps only the coordinates that are known`() {
        assertEquals(
            "block (2,0,0), warp 5, lane 3",
            CudaFocusPath(block = CudaDim3(2, 0, 0), warp = 5, lane = 3).describe()
        )
        assertEquals(
            "thread (9,1,0), device 0, lane 9",
            CudaFocusPath(thread = CudaDim3(9, 1, 0), device = 0, lane = 9).describe()
        )
        assertEquals("device 2, sm 4", CudaFocusPath(device = 2, sm = 4).describe())
    }

    @Test
    fun `a default snapshot is empty and assumes CUDA is available`() {
        val snapshot = CudaFocusSnapshot()

        assertTrue(snapshot.isEmpty)
        assertTrue(snapshot.cudaAvailable)
        assertTrue(snapshot.warnings.isEmpty())
        assertNull(snapshot.selectedFrame)
        assertEquals(CudaFocusPath(), snapshot.focus)
        assertEquals(emptyList<CudaDeviceInfo>(), snapshot.devices)
        assertEquals(emptyList<CudaKernelInfo>(), snapshot.kernels)
        assertEquals(emptyList<CudaBlockInfo>(), snapshot.blocks)
        assertEquals(emptyList<CudaWarpInfo>(), snapshot.warps)
        assertEquals(emptyList<CudaLaneInfo>(), snapshot.lanes)
        assertEquals(emptyList<CudaThreadInfo>(), snapshot.threads)
        assertEquals(emptyList<CudaStackFrame>(), snapshot.frames)
        assertEquals(emptyList<CudaVariable>(), snapshot.variables)
    }

    @Test
    fun `snapshot emptiness only considers devices kernels and frames`() {
        assertTrue(CudaFocusSnapshot(blocks = listOf(blockRow(2))).isEmpty)
        assertTrue(CudaFocusSnapshot(warps = listOf(warpRow(5))).isEmpty)
        assertTrue(CudaFocusSnapshot(lanes = listOf(laneRow(7))).isEmpty)
        assertFalse(CudaFocusSnapshot(devices = listOf(device)).isEmpty)
        assertFalse(CudaFocusSnapshot(kernels = listOf(kernelRow())).isEmpty)
        assertFalse(
            CudaFocusSnapshot(frames = listOf(CudaStackFrame(level = 0, function = "vectorAdd")))
                .isEmpty
        )
    }

    @Test
    fun `snapshot construction keeps rows focus frames and warnings`() {
        val frame = CudaStackFrame(level = 0, function = "vectorAdd", file = "vectorAdd.cu", line = 9)
        val variable = CudaVariable(name = "i", value = "3", type = "int")
        val focus = CudaFocusPath(
            kernel = 3,
            block = CudaDim3(2, 0, 0),
            thread = CudaDim3(7, 0, 0),
            device = 0,
            sm = 1,
            warp = 5,
            lane = 7
        )

        val snapshot = CudaFocusSnapshot(
            devices = listOf(device),
            kernels = listOf(kernelRow()),
            blocks = listOf(blockRow(2)),
            warps = listOf(warpRow(5)),
            lanes = listOf(laneRow(7)),
            threads = listOf(threadRow()),
            focus = focus,
            frames = listOf(frame),
            selectedFrame = 0,
            variables = listOf(variable),
            cudaAvailable = false,
            warnings = listOf("info cuda warps: boom")
        )

        assertFalse(snapshot.isEmpty)
        assertEquals(focus, snapshot.focus)
        assertEquals(listOf(frame), snapshot.frames)
        assertEquals(0, snapshot.selectedFrame)
        assertEquals(listOf(variable), snapshot.variables)
        assertFalse(snapshot.cudaAvailable)
        assertEquals(listOf("info cuda warps: boom"), snapshot.warnings)
        assertEquals(1, snapshot.devices.size)
        assertEquals(1, snapshot.kernels.size)
        assertEquals(1, snapshot.blocks.size)
        assertEquals(1, snapshot.warps.size)
        assertEquals(1, snapshot.lanes.size)
        assertEquals(1, snapshot.threads.size)
        assertEquals("kernel 3, block (2,0,0), thread (7,0,0), device 0, sm 1, warp 5, lane 7", focus.describe())
    }

    @Test
    fun `rows default the optional columns`() {
        val block = CudaBlockInfo(blockIdx = CudaDim3(1), kernel = null, state = "Active")
        val lane = CudaLaneInfo(
            index = 0,
            device = 0,
            sm = 0,
            warp = 0,
            state = "Active",
            pc = "0x0",
            threadIdx = CudaDim3(0, 0, 0)
        )
        val thread = CudaThreadInfo(kernel = null, blockIdx = CudaDim3(1), threadIdx = CudaDim3(2))
        val snapshot = CudaFocusSnapshot(focus = CudaFocusPath(device = 0))

        assertNull(block.kernel)
        assertNull(block.toBlockIdx)
        assertNull(block.count)
        assertNull(block.device)
        assertNull(block.sm)
        assertFalse(block.focused)
        assertEquals("", lane.exception)
        assertFalse(lane.focused)
        assertNull(thread.kernel)
        assertNull(thread.device)
        assertNull(thread.sm)
        assertNull(thread.warp)
        assertNull(thread.lane)
        assertEquals("", thread.pc)
        assertEquals("", thread.fileName)
        assertNull(thread.line)
        assertFalse(thread.focused)
        assertEquals("device 0", snapshot.focus.describe())
    }

    @Test
    fun `the first starred row of a table wins`() {
        val focus = CudaFocusDerivation.derive(
            CudaFocusSnapshot(
                lanes = listOf(laneRow(7, focused = true), laneRow(9, focused = true)),
                warps = listOf(warpRow(5, focused = true)),
                blocks = listOf(blockRow(2, focused = true))
            )
        )

        assertEquals(CudaDim3(7, 0, 0), focus.thread)
        assertEquals(7, focus.lane)
        assertEquals("thread (7,0,0), device 0, sm 1, warp 5, lane 7", focus.describe())
    }

    @Test
    fun `a focused block derives hardware coordinates without a device table`() {
        val focus = CudaFocusDerivation.derive(
            CudaFocusSnapshot(
                kernels = listOf(kernelRow(focused = false)),
                blocks = listOf(blockRow(2, focused = true))
            )
        )

        assertEquals(CudaFocusPath(kernel = 3, block = CudaDim3(2, 0, 0), device = 0, sm = 1), focus)
        assertEquals("kernel 3, block (2,0,0), device 0, sm 1", focus.describe())
    }

    @Test
    fun `a focused lane beats a focused warp block and device`() {
        val focus = CudaFocusDerivation.derive(
            CudaFocusSnapshot(
                devices = listOf(device.copy(focused = true)),
                blocks = listOf(blockRow(2, focused = true)),
                warps = listOf(warpRow(5, focused = true)),
                lanes = listOf(laneRow(7, focused = true))
            )
        )

        assertNull(focus.kernel)
        assertNull(focus.block)
        assertEquals(CudaDim3(7, 0, 0), focus.thread)
        assertEquals(7, focus.lane)
    }

    @Test
    fun `unstarred rows leave the model empty`() {
        val focus = CudaFocusDerivation.derive(
            CudaFocusSnapshot(
                devices = listOf(device),
                kernels = listOf(kernelRow()),
                blocks = listOf(blockRow(2)),
                warps = listOf(warpRow(5)),
                lanes = listOf(laneRow(7)),
                threads = listOf(threadRow()),
                frames = listOf(CudaStackFrame(level = 0, function = "vectorAdd"))
            )
        )

        assertEquals(CudaFocusPath(), focus)
        assertTrue(focus.isEmpty)
        assertNull(focus.describe())
    }
}
