/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.runconfig

import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.toolchain.settings.ToolchainProfile
import com.gpudev.toolchain.settings.ToolchainRemoteSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CudaGdbBackendLabelTest {

    @Test
    fun `local profile shows the local backend and its name`() {
        val profile = ToolchainProfile.local().copy(name = "Workstation")

        assertEquals("Backend: Local · profile \"Workstation\"", backendText(profile))
        assertTrue(backendTooltip(profile).contains("on this machine"), backendTooltip(profile))
    }

    @Test
    fun `plugin ssh profile shows host and shared filesystem backend`() {
        val profile = ToolchainProfile(
            id = "ssh",
            name = "GPU host",
            kind = ToolchainKind.PLUGIN_SSH_SHARED_FS,
            remote = ToolchainRemoteSettings(host = "gpu.example")
        )

        assertEquals(
            "Backend: Plugin SSH (shared filesystem) @ gpu.example · profile \"GPU host\"",
            backendText(profile)
        )
        val tooltip = backendTooltip(profile)
        assertTrue(tooltip.contains("ssh -T"), tooltip)
        assertTrue(tooltip.contains("gpu.example"), tooltip)
    }

    @Test
    fun `plugin ssh profile without host says the host is not set`() {
        val profile = ToolchainProfile(
            id = "ssh",
            name = "GPU host",
            kind = ToolchainKind.PLUGIN_SSH_SHARED_FS
        )

        assertTrue(backendText(profile).contains("<host not set>"), backendText(profile))
        assertTrue(backendTooltip(profile).contains("<host not set>"), backendTooltip(profile))
    }

    @Test
    fun `clion ssh profile is marked unsupported with an actionable tooltip`() {
        val profile = ToolchainProfile(
            id = "clion",
            name = "CLion",
            kind = ToolchainKind.CLION_SSH_DEFAULT
        )

        assertEquals(
            "Backend: CLion SSH — not supported for interactive cuda-gdb",
            backendText(profile)
        )
        val tooltip = backendTooltip(profile)
        assertTrue(tooltip.contains("Settings | Tools | GPU Dev Accelerator"), tooltip)
        assertTrue(tooltip.contains("Plugin SSH"), tooltip)
    }
}
