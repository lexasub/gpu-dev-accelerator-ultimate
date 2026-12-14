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
        assertTrue(snapshot.frames.isEmpty())
        assertNull(snapshot.selectedFrame)
    }

    @Test
    fun `frames default to the first level and keep variables of the selection`() {
        val assembler = CudaSnapshotAssembler()
        assembler.acceptFrames(
            "stack=[frame={level=\"0\",func=\"kernel\",file=\"k.cu\",line=\"3\"}," +
                "frame={level=\"1\",func=\"main\"}]"
        )
        assembler.acceptVariables(
            0,
            "variables=[{name=\"sum\",type=\"float\",value=\"1.5\"},{name=\"buf\",type=\"float *\"}]"
        )

        val snapshot = assembler.build()

        assertEquals(2, snapshot.frames.size)
        assertEquals(0, snapshot.selectedFrame)
        assertEquals(listOf("sum", "buf"), snapshot.variables.map { it.name })
        assertTrue(snapshot.variables[1].expandable)
    }

    @Test
    fun `var objects patch the variable and attach children`() {
        val assembler = CudaSnapshotAssembler()
        assembler.acceptFrames("stack=[frame={level=\"0\",func=\"main\"}]")
        assembler.acceptVariables(0, "variables=[{name=\"buf\",type=\"float *\"}]")
        assembler.acceptVarObject(0, "buf", "name=\"var1\",numchild=\"2\",value=\"0x0\",type=\"float *\"")
        assembler.acceptVarChildren(
            "var1",
            "children=[child={name=\"var1[0]\",exp=\"[0]\",type=\"float\",value=\"1.0\"}," +
                "child={name=\"var1[1]\",exp=\"[1]\",type=\"float\",value=\"2.0\"}]"
        )

        val variable = assembler.build().variables.single()

        assertEquals("var1", variable.varObj)
        assertEquals(listOf("[0]", "[1]"), variable.children.map { it.name })
    }

    @Test
    fun `a missing cuda command marks the session as plain gdb`() {
        val assembler = CudaSnapshotAssembler()
        assembler.reject(CudaInfoKind.DEVICES, "Undefined info command: \"cuda devices\".")
        assembler.reject(CudaInfoKind.KERNELS, "Undefined info command: \"cuda kernels\".")

        val snapshot = assembler.build()

        assertFalse(snapshot.cudaAvailable)
        assertEquals(1, snapshot.warnings.size)
        assertTrue(snapshot.warnings.single().startsWith("CUDA commands unavailable"))
    }

    @Test
    fun `registers are parsed and reset clears them`() {
        val assembler = CudaSnapshotAssembler()
        assembler.acceptRegisters("R0  0x1  1\npc  0x2  0x2 <f>\n")

        val snapshot = assembler.build()
        assertEquals(listOf("R0", "pc"), snapshot.registers.map { it.name })
        assertEquals("0x1 1", snapshot.registers.first().displayValue)

        assembler.reset()
        assertTrue(assembler.build().registers.isEmpty())
    }
}
