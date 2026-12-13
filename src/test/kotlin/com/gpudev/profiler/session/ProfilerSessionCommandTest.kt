/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.session

import com.gpudev.hostkit.remote.ToolArtifactKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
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
    fun `ncu attach uses the verified mode and process id flags without a program`() {
        val request = ncuAttachRequest(pid = 4242)

        assertEquals(
            listOf(
                "/usr/bin/ncu",
                "--set", "basic",
                "--export", "/home/dev/project/.gpudev/profiler/20261213-101500-ncu/profile.ncu-rep",
                "--force-overwrite",
                "--mode=attach",
                "--hostname", "127.0.0.1",
                "--process-id", "4242"
            ),
            ProfilerSessionCommand.build("/usr/bin/ncu", request)
        )
    }

    @Test
    fun `nsys attach keeps the requested attach shape and the report prefix`() {
        val request = nsysAttachRequest(trace = listOf("cuda", "vulkan"), pid = 5150)

        assertEquals(
            listOf(
                "/usr/bin/nsys",
                "profile",
                "--attach", "5150",
                "--trace=cuda,vulkan",
                "--force-overwrite=true",
                "-o", "/home/dev/project/.gpudev/profiler/20261213-101500-nsys/profile"
            ),
            ProfilerSessionCommand.build("/usr/bin/nsys", request)
        )
    }

    @Test
    fun `attach drops the program input artifact but keeps report mapping`() {
        val ncu = ProfilerSessionCommand.invocation("/usr/bin/ncu", ncuAttachRequest())
        val nsys = ProfilerSessionCommand.invocation("/usr/bin/nsys", nsysAttachRequest())

        assertEquals(listOf(ToolArtifactKind.OUTPUT), ncu.artifacts.map { it.kind })
        assertEquals(
            listOf(ToolArtifactKind.OUTPUT, ToolArtifactKind.PATH_REFERENCE),
            nsys.artifacts.map { it.kind }
        )
        assertTrue(nsys.command.contains(nsysAttachRequest().nsysOutputPrefix.absolutePath))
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
    fun `nsys invocation maps the output prefix so remote adapters rewrite -o`() {
        val request = nsysRequest()
        val invocation = ProfilerSessionCommand.invocation("/usr/bin/nsys", request)

        assertEquals(
            listOf(ToolArtifactKind.INPUT, ToolArtifactKind.OUTPUT, ToolArtifactKind.PATH_REFERENCE),
            invocation.artifacts.map { it.kind }
        )
        assertEquals(request.nsysOutputPrefix, invocation.artifacts[2].file)
        assertTrue(invocation.command.contains(request.nsysOutputPrefix.absolutePath))
    }

    @Test
    fun `same second runs get distinct output directories`() {
        val base = ProfilerSessionLayout.outputDirectory(projectRoot, ProfilerSessionTool.NCU, stamp)
        val taken = mutableSetOf(base)

        val second = ProfilerSessionLayout.uniqueOutputDirectory(base) { it in taken }
        assertEquals(File(base.parentFile, "${base.name}-2"), second)
        taken += second

        val third = ProfilerSessionLayout.uniqueOutputDirectory(base) { it in taken }
        assertEquals(File(base.parentFile, "${base.name}-3"), third)
    }

    @Test
    fun `a free output directory keeps its timestamp name`() {
        val base = ProfilerSessionLayout.outputDirectory(projectRoot, ProfilerSessionTool.NCU, stamp)

        assertEquals(base, ProfilerSessionLayout.uniqueOutputDirectory(base) { false })
    }

    @Test
    fun `paths with spaces stay single argv elements`() {
        val executable = "/home/dev/my project/build/my app"
        val request = ncuRequest(
            executable = executable,
            arguments = listOf("--input", "/tmp/a b.txt")
        )

        val command = ProfilerSessionCommand.build("/usr/bin/ncu", request)

        assertEquals(executable, command[command.size - 3])
        assertEquals("/tmp/a b.txt", command.last())
        assertTrue(command.none { it.startsWith("\"") })
    }

    @Test
    fun `fallback display quotes paths with spaces`() {
        val rendered = ProfilerSessionCommand.renderForDisplay(
            listOf("/usr/bin/ncu", "--export", "/tmp/my report.ncu-rep")
        )

        assertTrue(rendered.contains("\"/tmp/my report.ncu-rep\""))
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

    @Test
    fun `timestamp zero pads single digit fields and drops sub second precision`() {
        assertEquals(
            "20260102-030405",
            ProfilerSessionLayout.timestamp(java.time.LocalDateTime.of(2026, 1, 2, 3, 4, 5))
        )
        assertEquals(
            stamp,
            ProfilerSessionLayout.timestamp(
                java.time.LocalDateTime.of(2026, 12, 13, 10, 15, 0, 987_654_321)
            )
        )
    }

    @Test
    fun `collision chain skips every taken suffix`() {
        val base = ProfilerSessionLayout.outputDirectory(projectRoot, ProfilerSessionTool.NCU, stamp)
        val taken = setOf(
            base,
            File(base.parentFile, "${base.name}-2"),
            File(base.parentFile, "${base.name}-3")
        )

        assertEquals(
            File(base.parentFile, "${base.name}-4"),
            ProfilerSessionLayout.uniqueOutputDirectory(base) { it in taken }
        )
    }

    @Test
    fun `output directory name contains the tool id for every profiler`() {
        ProfilerSessionTool.values().forEach { tool ->
            val directory = ProfilerSessionLayout.outputDirectory(projectRoot, tool, stamp)

            assertEquals("$stamp-${tool.id}", directory.name)
            assertTrue(directory.name.endsWith("-${tool.id}"))
            assertEquals(File(projectRoot, "${ProfilerSessionLayout.RELATIVE_ROOT}/$stamp-${tool.id}"), directory)
        }
    }

    @Test
    fun `each tool keeps its own profiling flags and not the other tool's`() {
        val ncu = ProfilerSessionCommand.build("/usr/bin/ncu", ncuRequest(ncuSet = NcuSets.DETAILED))
        val nsys = ProfilerSessionCommand.build("/usr/bin/nsys", nsysRequest(trace = listOf("cuda", "osrt")))

        assertEquals("--set", ncu[1])
        assertTrue(ncu.containsAll(listOf("--set", NcuSets.DETAILED, "--target-processes", "all")))
        assertTrue(ncu.none { it == "profile" || it.startsWith("--trace=") })
        assertTrue(ncu.none { it.startsWith("--force-overwrite=") })

        assertEquals("profile", nsys[1])
        assertTrue(nsys.containsAll(listOf("--trace=cuda,osrt", "--force-overwrite=true", "-o")))
        assertTrue(nsys.none { it == "--set" || it == "--target-processes" })
    }

    private fun ncuRequest(
        executable: String = "/home/dev/project/build/app",
        arguments: List<String> = listOf("--device", "0"),
        workingDirectory: String? = "/home/dev/project",
        ncuSet: String = NcuSets.BASIC
    ) = ProfilerSessionRequest(
        tool = ProfilerSessionTool.NCU,
        executable = executable,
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

    private fun ncuAttachRequest(pid: Int = 4242) = ProfilerSessionRequest(
        tool = ProfilerSessionTool.NCU,
        executable = "",
        outputDirectory = ProfilerSessionLayout.outputDirectory(projectRoot, ProfilerSessionTool.NCU, stamp),
        attachPid = pid
    )

    private fun nsysAttachRequest(trace: List<String> = listOf("cuda"), pid: Int = 4242) =
        ProfilerSessionRequest(
            tool = ProfilerSessionTool.NSYS,
            executable = "",
            outputDirectory = ProfilerSessionLayout.outputDirectory(
                projectRoot,
                ProfilerSessionTool.NSYS,
                stamp
            ),
            nsysTrace = trace,
            attachPid = pid
        )
}
