/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Regression tests built from verbatim cuda-gdb 12.9 output captured on an RTX 3060.
 *
 * Every snippet here is copied from `/opt/cuda/bin/cuda-gdb --interpreter=mi2` during the QA run
 * recorded in `docs/qa/cuda-gdb-real-2026-12-13.md`. They pin the shapes that only appear against a
 * real device: address-space qualified types, the `Invocation` column with an MI argument list, the
 * warp `First Active ThreadIdx` column and the structured `CudaFocus=` stop field.
 */
class CudaRealOutputRegressionTest {

    @Test
    fun `parses the real kernel invocation column`() {
        val text = listOf(
            "  Kernel Parent Dev Grid Status   SMs Mask GridDim BlockDim Invocation",
            "*      0      -   0    1 Active 0x00000055 (4,1,1)  (8,1,1) probeKernel(,args=[{name=\"out\"," +
                "value=\"0x7fffd1400000\"},{name=\"points\",value=\"0x7fffd1400200\"},{name=\"n\",value=\"32\"}]) "
        ).joinToString("\n")

        val kernels = CudaMiInfoParser.parseKernels(text)

        assertEquals(1, kernels.size)
        val kernel = kernels.single()
        assertEquals("probeKernel", kernel.name)
        assertEquals("out=0x7fffd1400000, points=0x7fffd1400200, n=32", kernel.args)
        assertEquals(CudaDim3(4, 1, 1), kernel.gridDim)
        assertEquals(CudaDim3(8, 1, 1), kernel.blockDim)
        assertTrue(kernel.focused)
    }

    @Test
    fun `parses a warp row with the first active thread index`() {
        val text = listOf(
            "  Wp Active Lanes Mask Divergent Lanes Mask          Active PC Kernel BlockIdx " +
                "First Active ThreadIdx",
            "Device 0 SM 0",
            "*  0        0x000000ff           0x00000000 0x00007fffd527d290      0  (0,0,0)  " +
                "              (0,0,0) "
        ).joinToString("\n")

        val warps = CudaMiInfoParser.parseWarps(text)

        assertEquals(1, warps.size)
        val warp = warps.single()
        assertEquals(0, warp.index)
        assertEquals(0, warp.device)
        assertEquals(0, warp.sm)
        assertEquals("0x000000ff", warp.activeLanesMask)
        assertEquals("0x00000000", warp.divergentLanesMask)
        assertEquals("0x00007fffd527d290", warp.pc)
        assertEquals(0, warp.kernel)
        assertEquals(CudaDim3(0, 0, 0), warp.blockIdx)
        assertTrue(warp.focused)
    }

    @Test
    fun `parses the real device table with three visible GPUs`() {
        val text = listOf(
            "  Dev PCI Bus/Dev ID                    Name Description SM Type SMs Warps/SM " +
                "Lanes/Warp Max Regs/Lane Active SMs Mask",
            "*   0        03:00.0 NVIDIA GeForce RTX 3060     GA106-A   sm_86  28       48         " +
                "32           255      0x00000055 ",
            "    1        83:00.0 NVIDIA GeForce RTX 3060     GA106-A   sm_86  28       48         " +
                "32           255      0x00000000 "
        ).joinToString("\n")

        val devices = CudaMiInfoParser.parseDevices(text)

        assertEquals(listOf(0, 1), devices.map { it.index })
        assertEquals("NVIDIA GeForce RTX 3060", devices[0].name)
        assertEquals("GA106-A", devices[0].description)
        assertEquals("sm_86", devices[0].smType)
        assertEquals(28, devices[0].smCount)
        assertEquals(48, devices[0].warpsPerSm)
        assertTrue(devices[0].focused)
        assertFalse(devices[1].focused)
    }

    @Test
    fun `parses the real block, thread and lane tables`() {
        val blocks = CudaMiInfoParser.parseBlocks(
            listOf(
                "  BlockIdx To BlockIdx Count   State ",
                "Kernel 0",
                "*  (0,0,0)     (3,0,0)     4 running "
            ).joinToString("\n")
        )
        val threads = CudaMiInfoParser.parseThreads(
            listOf(
                "  BlockIdx ThreadIdx To BlockIdx To ThreadIdx Count                 PC    Filename  Line ",
                "Kernel 0",
                "*  (0,0,0)   (0,0,0)     (3,0,0)      (7,0,0)    32 0x00007fffd527d290 mi_probe.cu    13 "
            ).joinToString("\n")
        )
        val lanes = CudaMiInfoParser.parseLanes(
            listOf(
                "  Ln  State         PC         ThreadIdx Exception ",
                "Device 0 SM 0 Warp 0",
                "*  0 active 0x00007fffd527d290   (0,0,0)    None   "
            ).joinToString("\n")
        )

        assertEquals(CudaDim3(3, 0, 0), blocks.single().toBlockIdx)
        assertEquals(4, blocks.single().count)
        assertEquals("running", blocks.single().state)
        assertEquals(CudaDim3(0, 0, 0), threads.single().blockIdx)
        assertEquals(0, threads.single().kernel)
        assertEquals("mi_probe.cu", threads.single().fileName)
        assertEquals(13, threads.single().line)
        assertEquals("active", lanes.single().state)
        assertEquals(CudaDim3(0, 0, 0), lanes.single().threadIdx)
        assertEquals("None", lanes.single().exception)
    }

    @Test
    fun `device-side variables expand through address space qualifiers`() {
        val variables = CudaMiStackParser.parseVariables(
            "variables=[{name=\"local\",type=\"@local Point\"}," +
                "{name=\"alias\",type=\"@generic Point * @local\",value=\"0x0 <faultKernel(int*)>\"}," +
                "{name=\"tid\",type=\"@register int\",value=\"<optimized out>\"}," +
                "{name=\"out\",arg=\"1\",type=\"@generic int * @parameter\",value=\"0x7fffd1400000\"}," +
                "{name=\"points\",arg=\"1\",type=\"@generic Point * @parameter\",value=\"0x7fffd1400200\"}," +
                "{name=\"n\",arg=\"1\",type=\"@parameter int\",value=\"32\"}]"
        )

        assertEquals(listOf("local", "alias", "tid", "out", "points", "n"), variables.map { it.name })
        assertTrue(variables[0].expandable, "@local Point is a struct")
        assertTrue(variables[1].expandable, "@generic Point * @local is a pointer")
        assertFalse(variables[2].expandable, "@register int is a scalar")
        assertTrue(variables[3].expandable, "@generic int * @parameter is a pointer")
        assertTrue(variables[4].expandable, "@generic Point * @parameter is a pointer")
        assertFalse(variables[5].expandable, "@parameter int is a scalar")
        assertTrue(variables[5].isArgument)
    }

    @Test
    fun `real var-object expansion nests struct members under the public node`() {
        val created = CudaMiStackParser.parseVarCreate(
            "name=\"var1\",numchild=\"1\",value=\"{...}\",type=\"@local Point\",has_more=\"0\""
        )
        val wrapper = CudaMiStackParser.parseVarChildren(
            "numchild=\"1\",children=[child={name=\"var2.public\",exp=\"public\",numchild=\"3\"," +
                "value=\"\"}],has_more=\"0\""
        )
        val members = CudaMiStackParser.parseVarChildren(
            "numchild=\"3\",children=[child={name=\"var2.public.x\",exp=\"x\",numchild=\"0\",value=\"\"," +
                "type=\"@generic int\"},child={name=\"var2.public.y\",exp=\"y\",numchild=\"0\",value=\"\"," +
                "type=\"@generic int\"},child={name=\"var2.public.w\",exp=\"w\",numchild=\"0\",value=\"\"," +
                "type=\"@generic float\"}],has_more=\"0\""
        )

        assertEquals("var1", created?.name)
        assertEquals(1, created?.numChildren)
        assertEquals("public", wrapper?.children?.single()?.name)
        assertEquals("var2.public", wrapper?.children?.single()?.varObj)
        assertTrue(wrapper?.children?.single()?.expandable == true, "public wrapper exposes its members")
        assertEquals(listOf("x", "y", "w"), members?.children?.map { it.name })
        assertEquals(listOf("var2.public.x", "var2.public.y", "var2.public.w"), members?.children?.map { it.varObj })
        assertFalse(members?.children?.first()?.expandable == true, "@generic int has no children")
        assertEquals("{...}", CudaVariable(name = "public", expandable = true).displayValue)
    }

    @Test
    fun `reads focus from the structured stop field`() {
        val line = "*stopped,CudaFocus={device=\"0\",sm=\"0\",warp=\"0\",lane=\"0\",kernel=\"0\"," +
            "grid=\"1\",blockIdx=\"(0,0,0)\",threadIdx=\"(0,0,0)\"},reason=\"breakpoint-hit\"," +
            "disp=\"keep\",bkptno=\"2\",locno=\"2\",frame={addr=\"0x00007fffd527d290\"," +
            "func=\"probeKernel\",file=\"mi_probe.cu\",fullname=\"/tmp/gpudev-qa-main/mi_probe.cu\"," +
            "line=\"13\",arch=\"m68k\"},thread-id=\"1\",stopped-threads=\"all\",core=\"64\""

        val record = CudaMiRecords.parse(line)
        assertInstanceOf(CudaMiRecord.Async::class.java, record)
        val async = record as CudaMiRecord.Async
        assertEquals("stopped", async.name)
        assertEquals("breakpoint-hit", async.reason)
        assertTrue(async.body.contains("CudaFocus="))

        val focus = CudaFocusParser.parseStopFocus(async.body)

        assertEquals(0, focus?.kernel)
        assertEquals(CudaDim3(0, 0, 0), focus?.block)
        assertEquals(CudaDim3(0, 0, 0), focus?.thread)
        assertEquals(0, focus?.device)
        assertEquals(0, focus?.sm)
        assertEquals(0, focus?.warp)
        assertEquals(0, focus?.lane)
    }

    @Test
    fun `host main locals keep the plain type shape`() {
        val variables = CudaMiStackParser.parseVariables(
            "variables=[{name=\"argv\",arg=\"1\",type=\"char **\",value=\"0x7fffffffeb78\"}," +
                "{name=\"hOut\",type=\"int [32]\"}]"
        )

        assertTrue(variables[0].expandable)
        assertTrue(variables[1].expandable)
        assertTrue(variables[1].value.isBlank())
    }
}
