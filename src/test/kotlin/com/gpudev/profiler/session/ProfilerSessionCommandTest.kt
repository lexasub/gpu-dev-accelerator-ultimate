/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.session

import com.gpudev.toolchain.exec.ToolArtifactKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.io.File

class ProfilerSessionCommandTest {

    private val projectRoot = File("/home/dev/project")
    private val stamp = "20261213-101500"

    @Test
    fun `ncu command exports a report and passes program arguments`() {
        val request = ncuRequest(arguments = listOf("--device", "0"), ncuSet = NcuSets.FULL)

        assertEquals(
            listOf(
                "/usr/local/cuda/bin/ncu",
                "--set", "full",
                "--target-processes", "all",
                "--export", "/home/dev/project/.gpudev/profiler/20261213-101500-ncu/profile.ncu-rep",
                "--force-overwrite",
                "/home/dev/project/build/app",
                "--device", "0"
            ),
            ProfilerSessionCommand.build("/usr/local/cuda/bin/ncu", request)
        )
    }

    @Test
    fun `nsys command writes the report prefix next to the mapped project root`() {
        val request = nsysRequest(trace = listOf("cuda", "vulkan"))

        assertEquals(
            listOf(
                "/usr/local/cuda/bin/nsys",
                "profile",
                "--trace=cuda,vulkan",
                "--force-overwrite=true",
                "-o", "/home/dev/project/.gpudev/profiler/20261213-101500-nsys/profile",
                "/home/dev/project/build/app",
                "cube", "1"
            ),
            ProfilerSessionCommand.build("/usr/local/cuda/bin/nsys", request)
        )
    }

    @Test
    fun `output directory and report names are deterministic`() {
        val ncu = ncuRequest()
        val nsys = nsysRequest()

        assertEquals(File(projectRoot, ".gpudev/profiler/20261213-101500-ncu"), ncu.outputDirectory)
        assertEquals(File(projectRoot, ".gpudev/profiler/20261213-101500-nsys"), nsys.outputDirectory)
        assertEquals(File(ncu.outputDirectory, "profile.ncu-rep"), ncu.reportFile)
        assertEquals(File(nsys.outputDirectory, "profile.nsys-rep"), nsys.reportFile)
        assertEquals(File(nsys.outputDirectory, "profile"), nsys.nsysOutputPrefix)
    }

    @Test
    fun `invocation declares program input report output and mapped working directory`() {
        val invocation = ProfilerSessionCommand.invocation("/usr/bin/ncu", ncuRequest())

        assertEquals(File("/home/dev/project"), invocation.workDir)
        assertEquals(
            listOf(ToolArtifactKind.INPUT, ToolArtifactKind.OUTPUT),
            invocation.artifacts.map { it.kind }
        )
        assertEquals(
            listOf(File("/home/dev/project/build/app"), ncuRequest().reportFile),
            invocation.artifacts.map { it.file }
        )
    }

    @Test
    fun `blank working directory leaves the adapter default`() {
        val invocation = ProfilerSessionCommand.invocation("/usr/bin/ncu", ncuRequest(workingDirectory = "  "))

        assertNull(invocation.workDir)
    }

    @Test
    fun `timestamp is deterministic for a supplied clock`() {
        assertEquals(
            "20261213-101500",
            ProfilerSessionLayout.timestamp(java.time.LocalDateTime.of(2026, 12, 13, 10, 15, 0))
        )
    }

    private fun ncuRequest(
        arguments: List<String> = listOf("--device", "0"),
        workingDirectory: String? = "/home/dev/project",
        ncuSet: String = NcuSets.BASIC
    ) = ProfilerSessionRequest(
        tool = ProfilerSessionTool.NCU,
        executable = "/home/dev/project/build/app",
        arguments = arguments,
        workingDirectory = workingDirectory,
        outputDirectory = ProfilerSessionLayout.outputDirectory(projectRoot, ProfilerSessionTool.NCU, stamp),
        ncuSet = ncuSet
    )

    private fun nsysRequest(
        trace: List<String> = listOf("cuda"),
        workingDirectory: String? = "/home/dev/project"
    ) = ProfilerSessionRequest(
        tool = ProfilerSessionTool.NSYS,
        executable = "/home/dev/project/build/app",
        arguments = listOf("cube", "1"),
        workingDirectory = workingDirectory,
        outputDirectory = ProfilerSessionLayout.outputDirectory(projectRoot, ProfilerSessionTool.NSYS, stamp),
        nsysTrace = trace
    )
}
