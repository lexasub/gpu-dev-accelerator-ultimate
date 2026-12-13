/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.vulkan.debug

import com.gpudev.hostkit.remote.ToolResult
import com.gpudev.vulkan.renderdoc.RenderDocCaptureOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class RenderDocDebuggerProviderTest {

    @Test
    fun `availability is ready when renderdoccmd resolved`() {
        val availability = provider().availability("/usr/bin/renderdoccmd", flavorReason = null, profileName = "Local")

        assertTrue(availability.available)
    }

    @Test
    fun `availability degrades with the missing tool message`() {
        val availability = provider().availability(null, flavorReason = null, profileName = "Local")

        assertFalse(availability.available)
        assertTrue(availability.reason.orEmpty().contains("renderdoccmd"))
        assertTrue(availability.reason.orEmpty().contains("Local"))
    }

    @Test
    fun `availability honors the profile flavor gate`() {
        val availability = provider().availability(
            toolPath = "/usr/bin/renderdoccmd",
            flavorReason = "Active GPU toolchain profile 'CUDA' does not include Vulkan tools.",
            profileName = "CUDA"
        )

        assertFalse(availability.available)
        assertTrue(availability.reason.orEmpty().contains("does not include Vulkan tools"))
    }

    @Test
    fun `explicit capture template is normalized and default lives in the build tree`() {
        val explicit = RenderDocDebuggerProvider.template(
            baseDirectory = "/home/dev/project",
            request = request(captureFile = "/tmp/cube.rdc"),
            timestamp = "20261213-101500"
        )
        val default = RenderDocDebuggerProvider.template(
            baseDirectory = "/home/dev/project",
            request = request(captureFile = "  "),
            timestamp = "20261213-101500"
        )

        assertEquals("/tmp/cube", explicit)
        assertEquals("/home/dev/project/build/renderdoc/vkcube-20261213-101500", default)
    }

    @Test
    fun `capture command delegates to the shared builder`() {
        val command = RenderDocDebuggerProvider.captureCommand(
            tool = "/usr/bin/renderdoccmd",
            baseDirectory = "/home/dev/project",
            request = request(),
            timestamp = "20261213-101500"
        )

        assertEquals(
            listOf(
                "/usr/bin/renderdoccmd",
                "capture",
                "-w",
                "-c",
                "/home/dev/project/build/renderdoc/vkcube-20261213-101500",
                "-d",
                "/home/dev/project",
                "vkcube",
                "--c",
                "2"
            ),
            command
        )
    }

    @Test
    fun `successful capture maps to a neutral outcome with the produced file`() {
        val capture = File("/home/dev/project/build/renderdoc/vkcube_frame0.rdc")
        val outcome = provider().toOutcome(
            RenderDocCaptureOutcome(
                profileName = "Local",
                tool = "/usr/bin/renderdoccmd",
                command = listOf("renderdoccmd", "capture", "vkcube"),
                template = "/home/dev/project/build/renderdoc/vkcube",
                result = ToolResult(0, "", "", false),
                captures = listOf(capture)
            )
        )

        assertTrue(outcome.success)
        assertEquals(RenderDocDebuggerProvider.ID, outcome.providerId)
        assertEquals(listOf(capture), outcome.captures)
        assertEquals(listOf("renderdoccmd", "capture", "vkcube"), outcome.command)
        assertTrue(outcome.message.contains("vkcube_frame0.rdc"))
    }

    @Test
    fun `missing tool failure maps to an unsuccessful outcome`() {
        val outcome = provider().toOutcome(
            RenderDocCaptureOutcome(
                profileName = "Local",
                tool = null,
                command = emptyList(),
                template = "",
                result = null,
                captures = emptyList(),
                failure = "renderdoccmd was not found for profile 'Local'."
            )
        )

        assertFalse(outcome.success)
        assertEquals("renderdoccmd was not found for profile 'Local'.", outcome.message)
    }

    @Test
    fun `nonzero exit keeps the first output line and exit code`() {
        val outcome = provider().toOutcome(
            RenderDocCaptureOutcome(
                profileName = "Local",
                tool = "/usr/bin/renderdoccmd",
                command = listOf("renderdoccmd", "capture", "vkcube"),
                template = "/tmp/cube",
                result = ToolResult(2, "", "injection failed", false),
                captures = emptyList()
            )
        )

        assertFalse(outcome.success)
        assertTrue(outcome.message.contains("exited with 2"))
        assertTrue(outcome.message.contains("injection failed"))
    }

    @Test
    fun `clean run without a capture names the template`() {
        val outcome = provider().toOutcome(
            RenderDocCaptureOutcome(
                profileName = "Local",
                tool = "/usr/bin/renderdoccmd",
                command = listOf("renderdoccmd", "capture", "vkcube"),
                template = "/tmp/cube",
                result = ToolResult(0, "", "", false),
                captures = emptyList()
            )
        )

        assertFalse(outcome.success)
        assertTrue(outcome.message.contains("/tmp/cube"))
    }

    private fun request(captureFile: String? = null): VulkanDebugLaunchRequest = VulkanDebugLaunchRequest(
        executable = "vkcube",
        arguments = listOf("--c", "2"),
        workingDirectory = "/home/dev/project",
        captureFile = captureFile
    )

    private fun provider(): RenderDocDebuggerProvider = RenderDocDebuggerProvider(
        renderDocTool = { null },
        renderDocGui = { null },
        captureRunner = { _, _ -> error("not used by these tests") }
    )
}
