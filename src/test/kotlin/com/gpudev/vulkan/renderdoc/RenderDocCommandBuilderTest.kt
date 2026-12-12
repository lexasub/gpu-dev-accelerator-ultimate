/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.vulkan.renderdoc

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

class RenderDocCommandBuilderTest {

    @Test
    fun `capture builds wait template workdir and program arguments`() {
        val command = RenderDocCommandBuilder.capture(
            tool = "/usr/bin/renderdoccmd",
            executable = "vkcube",
            arguments = listOf("--c", "2"),
            options = RenderDocCaptureOptions(
                workingDirectory = "/home/dev/project",
                captureFile = "/home/dev/project/build/renderdoc/cube",
                waitForExit = true,
                apiValidation = true
            )
        )

        assertEquals(
            listOf(
                "/usr/bin/renderdoccmd",
                "capture",
                "-w",
                "-c",
                "/home/dev/project/build/renderdoc/cube",
                "-d",
                "/home/dev/project",
                "--opt-api-validation",
                "vkcube",
                "--c",
                "2"
            ),
            command
        )
    }

    @Test
    fun `minimal capture omits optional switches`() {
        val command = RenderDocCommandBuilder.capture(
            tool = "renderdoccmd",
            executable = "/opt/app",
            arguments = emptyList(),
            options = RenderDocCaptureOptions(waitForExit = false)
        )

        assertEquals(listOf("renderdoccmd", "capture", "/opt/app"), command)
    }

    @Test
    fun `capture template with rdc suffix is normalized`() {
        assertEquals("/tmp/cube", RenderDocCommandBuilder.normalizeTemplate("/tmp/cube.rdc"))
        assertEquals("/tmp/cube", RenderDocCommandBuilder.normalizeTemplate("  /tmp/cube  "))

        val command = RenderDocCommandBuilder.capture(
            tool = "renderdoccmd",
            executable = "vkcube",
            arguments = emptyList(),
            options = RenderDocCaptureOptions(captureFile = "/tmp/cube.rdc")
        )

        assertEquals(listOf("renderdoccmd", "capture", "-w", "-c", "/tmp/cube", "vkcube"), command)
    }

    @Test
    fun `default template lives under the project build tree`() {
        val template = RenderDocCommandBuilder.defaultTemplate(
            "/home/dev/project",
            "/usr/bin/vkcube",
            "20261212-231500"
        )

        assertEquals("/home/dev/project/build/renderdoc/vkcube-20261212-231500", template)
        assertTrue(RenderDocCommandBuilder.defaultTemplate("/p", "", "stamp").contains("capture-stamp"))
    }

    @Test
    fun `default template sanitizes the executable name`() {
        val template = RenderDocCommandBuilder.defaultTemplate("/p", "/usr/bin/my app!(x)", "stamp")

        assertTrue(template.endsWith("my_app_x-stamp"))
    }

    @Test
    fun `timestamp is deterministic for a supplied clock`() {
        assertEquals(
            "20261212-231500",
            RenderDocCommandBuilder.timestamp(LocalDateTime.of(2026, 12, 12, 23, 15, 0))
        )
    }

    @Test
    fun `open command is renderdoc followed by the capture`() {
        assertEquals(
            listOf("renderdoc", "/tmp/cube_frame0.rdc"),
            RenderDocCommandBuilder.openCapture("renderdoc", "/tmp/cube_frame0.rdc")
        )
    }

    @Test
    fun `default capture directories are platform specific`() {
        assertTrue(
            RenderDocCommandBuilder.defaultCaptureDirectories("/home/dev", "/data", windows = false)
                .contains("/data/renderdoc/captures")
        )
        assertTrue(
            RenderDocCommandBuilder.defaultCaptureDirectories("C:\\Users\\dev", null, windows = true)
                .any { it.contains("RenderDoc") }
        )
    }

    @Test
    fun `matches renderdoc frame capture names and rejects other files`() {
        val template = "/tmp/captures/cube"

        assertTrue(RenderDocCaptureFiles.matches(template, "/tmp/captures/cube_frame0.rdc"))
        assertTrue(RenderDocCaptureFiles.matches(template, "/tmp/captures/cube_frame12.rdc"))
        assertTrue(RenderDocCaptureFiles.matches(template, "/tmp/captures/cube_frame12_2.rdc"))
        assertTrue(RenderDocCaptureFiles.matches(template, "/tmp/captures/cube_capture.rdc"))
        assertFalse(RenderDocCaptureFiles.matches(template, "/tmp/captures/other_frame0.rdc"))
        assertFalse(RenderDocCaptureFiles.matches(template, "/tmp/other/cube_frame0.rdc"))
        assertFalse(RenderDocCaptureFiles.matches(template, "/tmp/captures/cube_frame0.txt"))
    }

    @Test
    fun `produced keeps only new matching captures oldest first`() {
        val template = "/tmp/captures/cube"
        val files = listOf(
            CaptureFileStamp("/tmp/captures/cube_frame0.rdc", 100),
            CaptureFileStamp("/tmp/captures/cube_frame1.rdc", 300),
            CaptureFileStamp("/tmp/captures/cube_frame2.rdc", 200),
            CaptureFileStamp("/tmp/captures/old_frame0.rdc", 400)
        )

        val produced = RenderDocCaptureFiles.produced(template, files, sinceMs = 150)

        assertEquals(
            listOf("/tmp/captures/cube_frame2.rdc", "/tmp/captures/cube_frame1.rdc"),
            produced.map(CaptureFileStamp::path)
        )
    }

    @Test
    fun `default directory scan finds new rdc files only in its directories`() {
        val files = listOf(
            CaptureFileStamp("/data/renderdoc/captures/cube_frame0.rdc", 300),
            CaptureFileStamp("/data/renderdoc/captures/old_frame0.rdc", 100),
            CaptureFileStamp("/tmp/elsewhere/other_frame0.rdc", 300)
        )

        val produced = RenderDocCaptureFiles.producedInDirectories(
            directories = listOf("/data/renderdoc/captures"),
            files = files,
            sinceMs = 200
        )

        assertEquals(listOf("/data/renderdoc/captures/cube_frame0.rdc"), produced.map(CaptureFileStamp::path))
    }

    @Test
    fun `failure messages are actionable`() {
        val missing = RenderDocMessages.missingTool("Local")

        assertTrue(missing.contains("renderdoccmd"))
        assertTrue(missing.contains("pacman -S renderdoc"))
        assertTrue(missing.contains("Settings | Tools | GPU Dev Accelerator"))
        assertTrue(RenderDocMessages.unsupportedRemote().contains("CLion"))
        assertTrue(RenderDocMessages.missingGui().contains("renderdoc"))
        assertTrue(RenderDocMessages.noCaptureFound("/tmp/cube").contains("/tmp/cube"))
    }
}
