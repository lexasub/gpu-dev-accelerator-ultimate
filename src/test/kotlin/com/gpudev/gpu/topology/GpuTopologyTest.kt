/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.gpu.topology

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class GpuTopologyTest {

    @Test
    fun `parses one device row into a fully populated node`() {
        val csv = "  2 , NVIDIA H100 , 81559 , 1234 , 88 , 71 , 349.75  "

        val nodes = GpuTopologyParser.parseDeviceQuery(csv)

        assertEquals(1, nodes.size)
        val node = nodes.single()
        assertEquals(2, node.index)
        assertEquals("NVIDIA H100", node.name)
        assertEquals(81559, node.memoryTotalMiB)
        assertEquals(1234, node.memoryUsedMiB)
        assertEquals(88, node.utilizationPercent)
        assertEquals(71, node.temperatureC)
        assertEquals(349.75, node.powerDrawW, 1e-9)
    }

    @Test
    fun `keeps the node with zeroed metrics when numeric columns are unsupported`() {
        val csv = "0, NVIDIA A100, [N/A], [N/A], [N/A], [N/A], [N/A]"

        val node = GpuTopologyParser.parseDeviceQuery(csv).single()

        assertEquals(0, node.index)
        assertEquals("NVIDIA A100", node.name)
        assertEquals(0, node.memoryTotalMiB)
        assertEquals(0, node.memoryUsedMiB)
        assertEquals(0, node.utilizationPercent)
        assertEquals(0, node.temperatureC)
        assertEquals(0.0, node.powerDrawW, 1e-9)
    }

    @Test
    fun `groups parsed links into nvlink and bus families`() {
        val matrix = """
            GPU0 GPU1 GPU2 CPU Affinity
            GPU0 X    NV2  PHB  0-15
            GPU1 NV2  X    NV1  0-15
            GPU2 PHB  NV1  X    16-31
        """.trimIndent()

        val links = GpuTopologyParser.parseTopologyMatrix(matrix)
        val nvlink = links.filter { it.linkType.startsWith("NV") }
        val bus = links.filterNot { it.linkType.startsWith("NV") }

        assertEquals(listOf(GpuLink(0, 1, "NV2"), GpuLink(1, 2, "NV1")), nvlink)
        assertEquals(listOf(GpuLink(0, 2, "PHB")), bus)
        assertEquals(links.size, nvlink.size + bus.size)
        assertTrue(links.all { it.from < it.to })
    }

    @Test
    fun `empty output yields no devices and no links`() {
        assertTrue(GpuTopologyParser.parseDeviceQuery("").isEmpty())
        assertTrue(GpuTopologyParser.parseDeviceQuery("\n \n").isEmpty())
        assertTrue(GpuTopologyParser.parseTopologyMatrix("").isEmpty())
        assertTrue(GpuTopologyParser.parseTopologyMatrix("\n\n").isEmpty())
        assertTrue(GpuTopologyParser.parseTopologyMatrix("GPU0 GPU1").isEmpty())
    }

    @Test
    fun `keeps a device that has no link in the topology`() {
        val nodes = GpuTopologyParser.parseDeviceQuery(
            """
            0, GPU A, 1024, 0, 0, 30, 5.0
            1, GPU B, 1024, 0, 0, 31, 6.0
            """.trimIndent()
        )
        val links = GpuTopologyParser.parseTopologyMatrix(
            """
            GPU0 GPU1
            GPU0 X    X
            GPU1 X    X
            """.trimIndent()
        )

        val topology = GpuTopology(nodes = nodes, links = links)

        assertEquals(listOf(0, 1), topology.nodes.map { it.index })
        assertEquals("GPU B", topology.nodes[1].name)
        assertTrue(topology.links.isEmpty())
    }

    @Test
    fun `emits links in deterministic row major order regardless of spacing`() {
        val spaced = """
            GPU0 GPU1 GPU2 GPU3 CPU Affinity
            GPU0 X    NV2  NV1  SYS  0-15
            GPU1 NV2  X    NODE PIX  0-15
            GPU2 NV1  NODE X    PHB  16-31
            GPU3 SYS  PIX  PHB  X    16-31
        """.trimIndent()
        val tabbed = "\tGPU0\tGPU1\tGPU2\tGPU3\tCPU Affinity\n" +
            "GPU0\tX\tNV2\tNV1\tSYS\t0-15\n" +
            "GPU1\tNV2\tX\tNODE\tPIX\t0-15\n" +
            "GPU2\tNV1\tNODE\tX\tPHB\t16-31\n" +
            "GPU3\tSYS\tPIX\tPHB\tX\t16-31"

        val expected = listOf(
            GpuLink(0, 1, "NV2"),
            GpuLink(0, 2, "NV1"),
            GpuLink(0, 3, "SYS"),
            GpuLink(1, 2, "NODE"),
            GpuLink(1, 3, "PIX"),
            GpuLink(2, 3, "PHB")
        )

        assertEquals(expected, GpuTopologyParser.parseTopologyMatrix(spaced))
        assertEquals(expected, GpuTopologyParser.parseTopologyMatrix(tabbed))
    }
}
