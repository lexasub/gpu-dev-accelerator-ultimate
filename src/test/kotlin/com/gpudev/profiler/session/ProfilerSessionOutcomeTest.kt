/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.session

import com.gpudev.hostkit.remote.ToolResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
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
        val request = ncuRequest()

        val outcome = ProfilerSessionOutcomes.classify(request, success())

        val message = (outcome as ProfilerSessionOutcome.Failed).message
        assertTrue(message.startsWith("Nsight Compute (ncu) exited successfully but did not create profile.ncu-rep"))
        assertTrue(message.contains(tempDir.absolutePath))
    }

    @Test
    fun `empty report is rejected`() {
        val request = ncuRequest()
        request.reportFile.writeText("")

        val outcome = ProfilerSessionOutcomes.classify(request, success())

        val message = (outcome as ProfilerSessionOutcome.Failed).message
        assertTrue(message.startsWith("Nsight Compute (ncu) created an empty profile.ncu-rep"))
        assertTrue(message.contains(tempDir.absolutePath))
    }

    @Test
    fun `nsys report is classified by its real nsys-rep name`() {
        val request = nsysRequest()
        File(tempDir, "profile").writeText("prefix without the extension is not a report")

        val outcome = ProfilerSessionOutcomes.classify(request, success())

        val message = (outcome as ProfilerSessionOutcome.Failed).message
        assertTrue(message.contains("profile.nsys-rep"))
    }

    @Test
    fun `empty nsys report is rejected`() {
        val request = nsysRequest()
        request.reportFile.writeText("")

        val outcome = ProfilerSessionOutcomes.classify(request, success())

        assertTrue((outcome as ProfilerSessionOutcome.Failed).message.contains("empty profile.nsys-rep"))
    }

    @Test
    fun `output directory is created when missing`() {
        val directory = File(tempDir, ".gpudev/profiler/20261213-101500-ncu")

        assertNull(ProfilerSessionOutcomes.ensureOutputDirectory(directory))
        assertTrue(directory.isDirectory)
    }

    @Test
    fun `blocked output directory fails with an actionable message`() {
        val blocked = File(tempDir, "blocked")
        blocked.writeText("a file where the run directory should go")

        val message = ProfilerSessionOutcomes.ensureOutputDirectory(blocked)

        assertTrue(message != null)
        assertTrue(message!!.contains(blocked.absolutePath))
        assertTrue(message.contains("writable"))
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
    fun `cancelled run never imports a partial report`() {
        val request = ncuRequest()
        request.reportFile.writeText("partial")

        val outcome = ProfilerSessionOutcomes.classify(
            request,
            ToolResult(143, "profiling", "", false),
            canceled = true
        )

        assertTrue(outcome is ProfilerSessionOutcome.Canceled)
        assertTrue((outcome as ProfilerSessionOutcome.Canceled).message.contains("stopped"))
        assertTrue(outcome.message.contains(request.outputDirectory.absolutePath))
        assertTrue(request.reportFile.isFile)
    }

    @Test
    fun `cancel wins even when the killed process reported success`() {
        val request = ncuRequest()
        request.reportFile.writeText("report")

        val outcome = ProfilerSessionOutcomes.classify(request, success(), canceled = true)

        assertTrue(outcome is ProfilerSessionOutcome.Canceled)
    }

    @Test
    fun `the same non-zero result is canceled only when the run was canceled`() {
        val canceledRequest = ncuRequest()
        val failedRequest = ncuRequest()
        val killed = ToolResult(143, "", "killed by signal 15", false)

        val canceled = ProfilerSessionOutcomes.classify(canceledRequest, killed, canceled = true)
        val failed = ProfilerSessionOutcomes.classify(failedRequest, killed, canceled = false)

        assertTrue(canceled is ProfilerSessionOutcome.Canceled)
        assertEquals(ProfilerSessionOutcome.Failed("killed by signal 15"), failed)
        val canceledMessage = (canceled as ProfilerSessionOutcome.Canceled).message
        assertTrue(canceledMessage.contains("stopped"))
        assertTrue(canceledMessage.contains("Nsight Compute (ncu)"))
    }

    @Test
    fun `non-zero exit is failed even when the tool wrote a non-empty report`() {
        val request = ncuRequest()
        request.reportFile.writeText("report written before the failure")

        val outcome = ProfilerSessionOutcomes.classify(
            request,
            ToolResult(1, "report written to ${request.reportFile.name}", "", false)
        )

        assertEquals(
            ProfilerSessionOutcome.Failed("report written to profile.ncu-rep"),
            outcome
        )
        assertTrue(request.reportFile.isFile)
    }

    @Test
    fun `output directory that cannot be created names the missing path`() {
        val notADirectory = File(tempDir, "regular-file")
        notADirectory.writeText("a file where a parent directory should go")
        val directory = File(notADirectory, "20261213-101500-ncu")

        val message = ProfilerSessionOutcomes.ensureOutputDirectory(directory)

        assertEquals(
            "Could not create ${directory.absolutePath}. " +
                "Check that the project directory is writable, then run the profile again.",
            message
        )
        assertTrue(!directory.exists())
    }

    @Test
    fun `non-zero exit without any output falls back to the exit code message`() {
        val request = ncuRequest()

        assertEquals(
            ProfilerSessionOutcome.Failed("Nsight Compute (ncu) exited with code 1."),
            ProfilerSessionOutcomes.classify(request, ToolResult(1, "", "", false))
        )
        assertEquals(
            ProfilerSessionOutcome.Failed("Nsight Compute (ncu) exited with code 2."),
            ProfilerSessionOutcomes.classify(request, ToolResult(2, " \n", "\t ", false))
        )
    }

    @Test
    fun `nsys run maps its report name`() {
        val request = nsysRequest()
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

    private fun nsysRequest() = ProfilerSessionRequest(
        tool = ProfilerSessionTool.NSYS,
        executable = "/opt/app",
        outputDirectory = tempDir,
        nsysTrace = listOf("cuda")
    )

    private fun success() = ToolResult(0, "profiling done", "", false)
}
