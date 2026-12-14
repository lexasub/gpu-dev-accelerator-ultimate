/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CudaMiInfoParserTest {

    @Test
    fun `parses three RTX 3060 devices and the focused device`() {
        val text = listOf(
            "  Dev PCI Bus/Dev ID                       Name Description SM Type SMs Warps/SM " +
                "Lanes/Warp Max Regs/Lane Active SMs Mask",
            deviceRow(index = 0, pci = "01:00.0"),
            deviceRow(index = 1, pci = "02:00.0"),
            deviceRow(index = 2, pci = "03:00.0")
        ).joinToString("\n")

        val devices = CudaMiInfoParser.parseDevices(text)

        assertEquals(3, devices.size)
        assertEquals(listOf(0, 1, 2), devices.map { it.index })
        assertEquals("NVIDIA GeForce RTX 3060", devices[1].name)
        assertEquals("GA106-A", devices[1].description)
        assertEquals("sm_86", devices[1].smType)
        assertEquals(28, devices[1].smCount)
        assertEquals(16, devices[1].warpsPerSm)
        assertEquals(32, devices[1].lanesPerWarp)
        assertTrue(devices.none { it.focused })
    }

    private fun deviceRow(index: Int, pci: String, star: String = " "): String =
        "$star $index  $pci NVIDIA GeForce RTX 3060      GA106-A   sm_86  28  16  32  " +
            "255 0x00000000ffffffff"

    @Test
    fun `parses a focused device row`() {
        val text = "  Dev PCI Bus/Dev ID Name Description SM Type SMs Warps/SM Lanes/Warp Max Regs/Lane Mask\n" +
            "* 0 0000:01:00.0 NVIDIA RTX 3060 GA106-A sm_86 28 16 32 255 0x0000000000000001"

        val devices = CudaMiInfoParser.parseDevices(text)

        assertEquals(1, devices.size)
        assertTrue(devices.single().focused)
        assertEquals("NVIDIA RTX 3060", devices.single().name)
    }

    @Test
    fun `parses kernels across three devices`() {
        val text = """
              Kernel Parent Dev Grid Status   SMs Mask   GridDim  BlockDim      Name Args
            *      0      -   0    1 Active 0x00ffffff (240,1,1) (256,1,1) vectorAdd parms=...
                   1      -   1    1 Active 0x000000ff (120,1,1) (128,1,1) reduce parms=...
                   2      -   2    1 Active 0x00000003 (64,1,1)  (64,1,1)  saxpy parms=...
        """.trimIndent()

        val kernels = CudaMiInfoParser.parseKernels(text)

        assertEquals(3, kernels.size)
        assertEquals(listOf(0, 1, 2), kernels.map { it.index })
        assertEquals(listOf(0, 1, 2), kernels.map { it.device })
        assertEquals("vectorAdd", kernels[0].name)
        assertEquals(CudaDim3(240, 1, 1), kernels[0].gridDim)
        assertEquals(CudaDim3(256, 1, 1), kernels[0].blockDim)
        assertEquals("parms=...", kernels[0].args)
        assertTrue(kernels[0].focused)
        assertTrue(kernels.drop(1).none { it.focused })
    }

    @Test
    fun `parses coalesced blocks`() {
        val text = """
               BlockIdx   To BlockIdx  Count  State
            Kernel 0
            *  (0,0,0)    (239,0,0)    240    running
        """.trimIndent()

        val blocks = CudaMiInfoParser.parseBlocks(text)

        assertEquals(1, blocks.size)
        val block = blocks.single()
        assertEquals(CudaDim3(0, 0, 0), block.blockIdx)
        assertEquals(CudaDim3(239, 0, 0), block.toBlockIdx)
        assertEquals(240, block.count)
        assertEquals("running", block.state)
        assertEquals(0, block.kernel)
        assertNull(block.device)
        assertTrue(block.focused)
    }

    @Test
    fun `parses per-block rows with device and SM`() {
        val text = """
              BlockIdx   State    Dev SM
            Kernel 1
            *   (0,0,0)   running   0   0
                (1,0,0)   running   0   3
        """.trimIndent()

        val blocks = CudaMiInfoParser.parseBlocks(text)

        assertEquals(2, blocks.size)
        assertEquals(0, blocks[0].device)
        assertEquals(3, blocks[1].sm)
        assertEquals(CudaDim3(1, 0, 0), blocks[1].blockIdx)
        assertTrue(blocks[0].focused)
    }

    @Test
    fun `parses warps grouped by device and SM`() {
        val text = """
            Wp /Active Lanes Mask/ Divergent Lanes Mask/Active Physical PC/Kernel/BlockIdx
            Device 0 SM 0
            * 0    0xffffffff    0x00000000 0x000000000000001c    0    (0,0,0)
              1    0x0000ffff    0x00000001 0x0000000000000020    0    (0,0,0)
        """.trimIndent()

        val warps = CudaMiInfoParser.parseWarps(text)

        assertEquals(2, warps.size)
        assertEquals(0, warps[0].index)
        assertEquals(0, warps[0].device)
        assertEquals(0, warps[0].sm)
        assertEquals("0xffffffff", warps[0].activeLanesMask)
        assertEquals(0, warps[0].kernel)
        assertEquals(CudaDim3(0, 0, 0), warps[0].blockIdx)
        assertTrue(warps[0].focused)
        assertEquals("0x0000ffff", warps[1].activeLanesMask)
    }

    @Test
    fun `parses lanes grouped by warp`() {
        val text = """
              Ln  State         PC         ThreadIdx Exception
            Device 0 SM 0 Warp 0
            *  0 active 0x00007fffc725dad0   (0,0,0)    None
               1 active 0x00007fffc725dad0   (1,0,0)    None
        """.trimIndent()

        val lanes = CudaMiInfoParser.parseLanes(text)

        assertEquals(2, lanes.size)
        assertEquals(1, lanes[1].index)
        assertEquals(0, lanes[1].device)
        assertEquals(0, lanes[1].sm)
        assertEquals(0, lanes[1].warp)
        assertEquals("active", lanes[1].state)
        assertEquals(CudaDim3(1, 0, 0), lanes[1].threadIdx)
        assertEquals("None", lanes[1].exception)
        assertTrue(lanes[0].focused)
    }

    @Test
    fun `parses per-thread rows with warp and lane`() {
        val text = """
               BlockIdx  ThreadIdx  Virtual PC         Dev SM Wp Ln   Filename  Line
            Kernel 1
            *  (0,0,0)    (0,0,0)  0x000000000088f88c   0  0  0  0    acos.cu    376
               (0,0,0)    (1,0,0)  0x000000000088f88c   0  0  0  1    acos.cu    376
        """.trimIndent()

        val threads = CudaMiInfoParser.parseThreads(text)

        assertEquals(2, threads.size)
        assertEquals(1, threads[0].kernel)
        assertEquals(0, threads[0].device)
        assertEquals(0, threads[0].warp)
        assertEquals(1, threads[1].lane)
        assertEquals(CudaDim3(1, 0, 0), threads[1].threadIdx)
        assertEquals("acos.cu", threads[1].fileName)
        assertEquals(376, threads[1].line)
        assertTrue(threads[0].focused)
    }

    @Test
    fun `parses coalesced thread ranges`() {
        val text = """
              BlockIdx ThreadIdx To BlockIdx ThreadIdx Count   Virtual PC    Filename   Line
            Device 0 SM 0
            * (0,0,0)  (0,0,0)    (0,0,0)  (31,0,0)    32  0x000000000088f88c   acos.cu   376
        """.trimIndent()

        val threads = CudaMiInfoParser.parseThreads(text)

        assertEquals(1, threads.size)
        assertEquals(CudaDim3(0, 0, 0), threads.single().blockIdx)
        assertEquals(CudaDim3(0, 0, 0), threads.single().threadIdx)
        assertNull(threads.single().warp)
        assertEquals(0, threads.single().device)
        assertEquals("acos.cu", threads.single().fileName)
        assertEquals(376, threads.single().line)
        assertTrue(threads.single().focused)
    }

    @Test
    fun `parses focus from the current-focus command and switch announcements`() {
        val current = CudaFocusParser.parse(
            "block (0,0,0), thread (0,0,0), device 0, sm 0, warp 0, lane 0"
        )
        assertEquals(CudaDim3(0, 0, 0), current?.block)
        assertEquals(CudaDim3(0, 0, 0), current?.thread)
        assertEquals(0, current?.device)
        assertEquals(0, current?.lane)

        val announcement = CudaFocusParser.parse(
            "[Switching focus to CUDA kernel 1, grid 2, block (8,0,0), thread\n" +
                "(67,0,0), device 0, sm 1, warp 2, lane 3]"
        )
        assertEquals(1, announcement?.kernel)
        assertEquals(CudaDim3(8, 0, 0), announcement?.block)
        assertEquals(CudaDim3(67, 0, 0), announcement?.thread)
        assertEquals(1, announcement?.sm)
        assertEquals(2, announcement?.warp)
        assertEquals(3, announcement?.lane)
    }

    @Test
    fun `ignores headers, malformed rows and empty text`() {
        val text = """
            garbage
            Kernel x
              BlockIdx State Dev SM
            Kernel 0
               (0,0,0) broken
            * (0,0
        """.trimIndent()

        assertTrue(CudaMiInfoParser.parseDevices(text).isEmpty())
        assertTrue(CudaMiInfoParser.parseKernels(text).isEmpty())
        assertTrue(CudaMiInfoParser.parseBlocks(text).isEmpty())
        assertTrue(CudaMiInfoParser.parseWarps(text).isEmpty())
        assertTrue(CudaMiInfoParser.parseLanes(text).isEmpty())
        assertTrue(CudaMiInfoParser.parseThreads(text).isEmpty())
        assertTrue(CudaMiInfoParser.parseDevices("").isEmpty())
        assertNull(CudaFocusParser.parse(""))
    }

    @Test
    fun `rejoins invocation args containing spaces and tolerates malformed args`() {
        val text = """
              Kernel Parent Dev Grid Status   SMs Mask   GridDim  BlockDim      Name Args
            *      0      -   0    1 Active 0x00ffffff (1,1,1) (1,1,1) probeKernel(,args=[{name="out",value="0x7fffd1400000"}, {name="n",value="42"}])
                   1      -   0    1 Active 0x00ffffff (1,1,1) (1,1,1) broken(,args=[{name="out",value= }])
        """.trimIndent()

        val kernels = CudaMiInfoParser.parseKernels(text)

        assertEquals(2, kernels.size)
        assertEquals("probeKernel", kernels[0].name)
        assertEquals("out=0x7fffd1400000, n=42", kernels[0].args)
        assertEquals("broken", kernels[1].name)
        // malformed args must not throw; parser may return a best-effort/partial decode
        assertTrue(kernels[1].args.isNotBlank())
    }
}
