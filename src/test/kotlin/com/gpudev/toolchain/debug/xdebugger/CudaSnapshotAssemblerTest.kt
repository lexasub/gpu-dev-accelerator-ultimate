/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CudaSnapshotAssemblerTest {

    @Test
    fun `derives kernel focus from the star marker`() {
        val assembler = CudaSnapshotAssembler()
        assembler.accept(
            CudaInfoKind.KERNELS,
            """
                  Kernel Parent Dev Grid Status   SMs Mask   GridDim  BlockDim Name Args
                *      1      -   0    2 Active 0x00ffffff (240,1,1) (128,1,1) acos_main parms=...
            """.trimIndent()
        )

        val snapshot = assembler.build()

        assertEquals(1, snapshot.kernels.size)
        assertEquals(CudaFocusPath(kernel = 1, device = 0), snapshot.focus)
    }

    @Test
    fun `a focused thread wins over coarser focus markers`() {
        val assembler = CudaSnapshotAssembler()
        assembler.accept(
            CudaInfoKind.THREADS,
            """
                   BlockIdx  ThreadIdx  Virtual PC         Dev SM Wp Ln   Filename  Line
                Kernel 0
                   (0,0,0)    (4,0,0)  0x000000000088f88c   0  0  0  4    acos.cu    376
                *  (0,0,0)    (5,0,0)  0x000000000088f88c   0  0  0  5    acos.cu    376
            """.trimIndent()
        )

        val focus = assembler.build().focus

        assertEquals(0, focus.kernel)
        assertEquals(CudaDim3(5, 0, 0), focus.thread)
        assertEquals(5, focus.lane)
        assertEquals(0, focus.warp)
    }

    @Test
    fun `explicit focus query wins and failed tables become warnings`() {
        val assembler = CudaSnapshotAssembler()
        assembler.accept(
            CudaInfoKind.FOCUS,
            "block (0,0,0), thread (0,0,0), device 0, sm 0, warp 0, lane 0"
        )
        assembler.reject(CudaInfoKind.BLOCKS, "No CUDA kernel in focus")
        assembler.reject(CudaInfoKind.FOCUS, "not reported as a warning")

        val snapshot = assembler.build()

        assertEquals(0, snapshot.focus.device)
        assertEquals(CudaDim3(0, 0, 0), snapshot.focus.block)
        assertEquals(1, snapshot.warnings.size)
        assertTrue(snapshot.warnings.single().startsWith("info cuda blocks:"))
    }

    @Test
    fun `reset clears tables, focus and warnings`() {
        val assembler = CudaSnapshotAssembler()
        assembler.accept(
            CudaInfoKind.KERNELS,
            "  Kernel Parent Dev Grid Status SMs Mask GridDim BlockDim Name Args\n" +
                "* 1 - 0 2 Active 0x01 (1,1,1) (1,1,1) kernel parms=..."
        )
        assembler.reject(CudaInfoKind.WARPS, "boom")
        assembler.reset()

        val snapshot = assembler.build()

        assertTrue(snapshot.isEmpty)
        assertTrue(snapshot.focus.isEmpty)
        assertTrue(snapshot.warnings.isEmpty())
    }
}
