/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.diag

import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.toolchain.settings.ToolchainProfile
import com.gpudev.toolchain.settings.ToolchainRemoteSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProbeCommandPreviewTest {

    @Test
    fun `the wizard shows the exact local ssh line including the working root`() {
        val command = ProbeCommandPreview.wizard(pluginProfile())

        assertEquals(
            "ssh -o BatchMode=yes -o ConnectTimeout=10 -p 22 alice@gpu.example " +
                "'cd /work && exec true'",
            command!!.text
        )
        assertTrue(command.display.startsWith(command.label))
        assertTrue(command.display.contains(command.text))
    }

    @Test
    fun `the detection command is the exact ssh invocation for nvidia-smi`() {
        val profile = pluginProfile().apply { nvidiaSmiPath = "/opt/bin/nvidia-smi" }

        val command = ProbeCommandPreview.archDetection(profile)!!

        assertEquals(
            "ssh -o BatchMode=yes -o ConnectTimeout=10 -p 22 alice@gpu.example " +
                "'cd /work && exec /opt/bin/nvidia-smi " +
                "--query-gpu=name,compute_cap --format=csv,noheader'",
            command.text
        )
    }

    @Test
    fun `a blank host has nothing honest to render`() {
        val profile = profile(ToolchainKind.PLUGIN_SSH_SHARED_FS)
        assertNull(ProbeCommandPreview.wizard(profile))
        assertNull(ProbeCommandPreview.archDetection(profile))
    }

    @Test
    fun `unbalanced extra ssh options fall back to no preview instead of throwing`() {
        val profile = pluginProfile().apply { remote.extraSshOptions = "-o 'Broken" }

        assertNull(ProbeCommandPreview.wizard(profile))
    }

    @Test
    fun `local profiles get a short description without an ssh line`() {
        val wizard = ProbeCommandPreview.wizard(profile(ToolchainKind.LOCAL))!!
        val detection = ProbeCommandPreview.archDetection(profile(ToolchainKind.LOCAL))!!

        assertTrue(wizard.text.contains("nvidia-smi"))
        assertFalse(wizard.text.contains("ssh"))
        assertTrue(detection.text.startsWith("nvidia-smi"))
        assertTrue(detection.text.contains("compute_cap"))
    }

    @Test
    fun `clion profiles say that clion owns the command line`() {
        val command = ProbeCommandPreview.wizard(profile(ToolchainKind.CLION_SSH_DEFAULT))!!

        assertTrue(command.text.contains("CLion"))
        assertFalse(command.text.contains("ssh -o"))
    }

    private fun pluginProfile(): ToolchainProfile = profile(ToolchainKind.PLUGIN_SSH_SHARED_FS).apply {
        remote = ToolchainRemoteSettings(
            host = "gpu.example",
            port = 22,
            user = "alice",
            target = "/work",
            connectTimeoutSeconds = 10
        )
    }

    private fun profile(kind: ToolchainKind): ToolchainProfile =
        ToolchainProfile(id = "draft", name = "Draft", kind = kind)
}
