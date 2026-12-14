/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import com.gpudev.toolchain.debug.CudaGdbLaunchRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class CudaMiLaunchPlannerTest {

    @Test
    fun `injects the MI interpreter after a local cuda-gdb executable`() {
        val injected = CudaMiLaunchPlanner.inject(
            listOf("cuda-gdb", "-q", "--args", "/repo/build/app", "--image", "input.ppm")
        )

        assertEquals(
            listOf("cuda-gdb", "--interpreter=mi2", "-q", "--args", "/repo/build/app", "--image", "input.ppm"),
            injected
        )
    }

    @Test
    fun `recognises an absolute cuda-gdb path`() {
        val injected = CudaMiLaunchPlanner.inject(
            listOf("/usr/local/cuda/bin/cuda-gdb", "-p", "4242")
        )

        assertEquals(
            listOf("/usr/local/cuda/bin/cuda-gdb", "--interpreter=mi2", "-p", "4242"),
            injected
        )
    }

    @Test
    fun `injects into the remote shell command of the plugin SSH backend`() {
        val remote = "cd '/ws' && exec '/opt/cuda/bin/cuda-gdb' '--args' '/ws/app'"
        val injected = CudaMiLaunchPlanner.inject(listOf("ssh", "-tt", "gpu.example", remote))

        assertEquals(
            listOf(
                "ssh",
                "-tt",
                "gpu.example",
                "cd '/ws' && exec '/opt/cuda/bin/cuda-gdb' --interpreter=mi2 '--args' '/ws/app'"
            ),
            injected
        )
    }

    @Test
    fun `shell injection skips cuda-gdb-wrapper false positive and picks real cuda-gdb`() {
        val remote =
            "cd '/ws' && exec '/usr/bin/cuda-gdb-wrapper' '--shim' && '/opt/cuda/bin/cuda-gdb' '--args' '/ws/app'"
        val injected = CudaMiLaunchPlanner.inject(listOf("ssh", "-tt", "gpu.example", remote))

        assertEquals(
            listOf(
                "ssh",
                "-tt",
                "gpu.example",
                "cd '/ws' && exec '/usr/bin/cuda-gdb-wrapper' '--shim' && " +
                    "'/opt/cuda/bin/cuda-gdb' --interpreter=mi2 '--args' '/ws/app'"
            ),
            injected
        )
    }

    @Test
    fun `does not add the flag twice`() {
        val command = listOf("cuda-gdb", "--interpreter=mi2", "--args", "/app")
        assertEquals(command, CudaMiLaunchPlanner.inject(command))
    }

    @Test
    fun `returns null when no cuda-gdb executable is present`() {
        assertNull(CudaMiLaunchPlanner.inject(emptyList()))
        assertNull(CudaMiLaunchPlanner.inject(listOf("ssh", "gpu.example", "echo hi")))
    }

    @Test
    fun `plan keeps the resolved request metadata`() {
        val request = CudaGdbLaunchRequest(
            command = listOf("cuda-gdb", "--args", "/app"),
            workDirectory = File("/repo/build"),
            title = "cuda-gdb: app",
            header = "local"
        )

        val plan = assertInstanceOf(CudaMiLaunchPlan.Ready::class.java, CudaMiLaunchPlanner.plan(request))

        assertEquals(listOf("cuda-gdb", "--interpreter=mi2", "--args", "/app"), plan.argv)
        assertEquals(request.workDirectory, plan.workDirectory)
        assertEquals("cuda-gdb: app", plan.title)
        assertEquals("local", plan.header)
        assertTrue(plan.mapper == null)
    }
}
