/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.session

import com.gpudev.toolchain.exec.ToolResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ProfilerSessionOutcomeTest {

    @TempDir
    lateinit var tempDir: File

    @Test
    fun `successful run with a non-empty report is importable`() {
        val request = ncuRequest()
        request.reportFile.writeText("report")

        assertEquals(
            ProfilerSessionOutcome.Importable(request.reportFile),
            ProfilerSessionOutcomes.classify(request, success())
        )
    }

    @Test
    fun `failed run never imports even when a stale report exists`() {
        val request = ncuRequest()
        request.reportFile.writeText("stale")

        val outcome = ProfilerSessionOutcomes.classify(request, ToolResult(2, "", "error: no kernel", false))

        assertEquals(ProfilerSessionOutcome.Failed("error: no kernel"), outcome)
    }

    @Test
    fun `successful exit without a report is rejected`() {
        val outcome = ProfilerSessionOutcomes.classify(ncuRequest(), success())

        assertEquals(
            ProfilerSessionOutcome.Failed("Nsight Compute (ncu) did not create profile.ncu-rep."),
            outcome
        )
    }

    @Test
    fun `empty report is rejected`() {
        val request = ncuRequest()
        request.reportFile.writeText("")

        assertEquals(
            ProfilerSessionOutcome.Failed("Nsight Compute (ncu) created an empty profile.ncu-rep."),
            ProfilerSessionOutcomes.classify(request, success())
        )
    }

    @Test
    fun `timeout keeps the artifact but does not import`() {
        val request = ncuRequest()
        request.reportFile.writeText("partial")

        val outcome = ProfilerSessionOutcomes.classify(request, ToolResult(-1, "", "", true))

        assertTrue(outcome is ProfilerSessionOutcome.Failed)
        assertTrue((outcome as ProfilerSessionOutcome.Failed).message.contains("timed out"))
        assertTrue(request.reportFile.isFile)
    }

    @Test
    fun `nsys run maps its report name`() {
        val request = ProfilerSessionRequest(
            tool = ProfilerSessionTool.NSYS,
            executable = "/opt/app",
            outputDirectory = tempDir,
            nsysTrace = listOf("cuda")
        )
        request.reportFile.writeText("nsys")

        assertEquals(
            ProfilerSessionOutcome.Importable(File(tempDir, "profile.nsys-rep")),
            ProfilerSessionOutcomes.classify(request, success())
        )
    }

    private fun ncuRequest() = ProfilerSessionRequest(
        tool = ProfilerSessionTool.NCU,
        executable = "/opt/app",
        outputDirectory = tempDir
    )

    private fun success() = ToolResult(0, "profiling done", "", false)
}
