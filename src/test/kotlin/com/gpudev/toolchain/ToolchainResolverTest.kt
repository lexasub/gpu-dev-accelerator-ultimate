/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain

import com.gpudev.toolchain.settings.GpuDevSettings
import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.toolchain.settings.ToolchainPresentation
import com.gpudev.toolchain.settings.ToolchainProfile
import com.gpudev.toolchain.settings.ToolchainRemoteSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import com.gpudev.hostkit.remote.IdentityPathMapper

class ToolchainResolverTest {

    private val local = ToolchainProfile(
        id = "local",
        name = "Local",
        kind = ToolchainKind.LOCAL,
        gpuArch = "sm_75"
    )
    private val rtx5090 = ToolchainProfile(
        id = "5090",
        name = "5090",
        kind = ToolchainKind.PLUGIN_SSH_SHARED_FS,
        nvccPath = "/opt/cuda-13/bin/nvcc",
        gpuArch = "sm_120",
        remote = ToolchainRemoteSettings(host = "gpu5090.example")
    )
    private val rtx3060 = ToolchainProfile(
        id = "3060",
        name = "3060",
        kind = ToolchainKind.PLUGIN_SSH_SHARED_FS,
        nvccPath = "/opt/cuda-12/bin/nvcc",
        gpuArch = "sm_86",
        remote = ToolchainRemoteSettings(host = "gpu3060.example")
    )
    private val state = GpuDevSettings.State(
        profiles = mutableListOf(local, rtx5090, rtx3060),
        selectedProfileId = "local"
    )

    @Test
    fun `an explicit override wins over project and application selections`() {
        val profile = ToolchainResolver.selectProfile(state, projectProfileId = "5090", explicitProfileId = "3060")

        assertEquals("3060", profile.id)
        assertEquals("sm_86", profile.gpuArch)
        assertEquals("/opt/cuda-12/bin/nvcc", profile.nvccPath)
    }

    @Test
    fun `the project selection wins over the application selection`() {
        val profile = ToolchainResolver.selectProfile(state, projectProfileId = "5090")

        assertEquals("5090", profile.id)
        assertEquals("sm_120", profile.gpuArch)
    }

    @Test
    fun `the application selection is used when the project has no override`() {
        val profile = ToolchainResolver.selectProfile(state, projectProfileId = null)

        assertEquals("local", profile.id)
    }

    @Test
    fun `stale ids fall through to the next level`() {
        val staleExplicit = ToolchainResolver.selectProfile(state, projectProfileId = "5090", explicitProfileId = "removed")
        val staleProject = ToolchainResolver.selectProfile(state, projectProfileId = "removed")

        assertEquals("5090", staleExplicit.id)
        assertEquals("local", staleProject.id)
    }

    @Test
    fun `a stale application selection falls back to the first profile`() {
        val staleState = state.copy(selectedProfileId = "removed")

        assertEquals("local", ToolchainResolver.selectProfile(staleState, projectProfileId = null).id)
    }

    @Test
    fun `an empty configuration falls back to a local profile`() {
        val empty = GpuDevSettings.State(profiles = mutableListOf(), selectedProfileId = "")

        assertEquals(ToolchainProfile.LOCAL_ID, ToolchainResolver.selectProfile(empty, null).id)
    }

    @Test
    fun `resolving with a project selection keeps that profile's mapper`() {
        val resolved = ToolchainResolver.resolve(state, projectProfileId = "5090", project = null)

        assertEquals("5090", resolved.profile.id)
        assertInstanceOf(IdentityPathMapper::class.java, resolved.mapper)
    }

    @Test
    fun `console banner names the profile, backend, arch, and host`() {
        assertEquals(
            "[profile: 5090 · PLUGIN_SSH_SHARED_FS · sm_120 · host: gpu5090.example]",
            ToolchainPresentation.consoleBanner(rtx5090)
        )
        assertEquals("[profile: Local · LOCAL · sm_75]", ToolchainPresentation.consoleBanner(local))
    }

    @Test
    fun `status text shows name, arch, and backend`() {
        assertEquals("3060 · sm_86 · Plugin SSH", ToolchainPresentation.statusText(rtx3060))
    }
}
