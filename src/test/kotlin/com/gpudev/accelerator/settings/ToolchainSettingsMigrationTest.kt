/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import com.intellij.util.xmlb.XmlSerializer

class ToolchainSettingsMigrationTest {

    @Test
    fun `migrates v1 flat values into local and clion profiles`() {
        val settings = GpuDevSettings()
        settings.loadState(
            GpuDevSettings.State(
                nvccPath = "/opt/cuda/bin/nvcc",
                gpuArch = "sm_90",
                extraNvccFlags = "-O3",
                sanitizerPath = "/opt/cuda/bin/compute-sanitizer",
                ncuPath = "/opt/cuda/bin/ncu",
                toolTimeoutSeconds = 120,
                transferRemoteFiles = true
            )
        )

        val state = settings.state
        assertEquals(GpuDevSettings.State.CURRENT_SCHEMA_VERSION, state.schemaVersion)
        assertEquals(listOf("local", "clion-ssh-default"), state.profiles.map { it.id })
        assertEquals(ToolchainProfile.LOCAL_ID, state.selectedProfileId)

        val local = state.profiles[0]
        assertEquals(ToolchainKind.LOCAL, local.kind)
        assertEquals("Local", local.name)
        assertEquals("/opt/cuda/bin/nvcc", local.nvccPath)
        assertEquals("sm_90", local.gpuArch)
        assertEquals("-O3", local.extraNvccFlags)
        assertEquals("/opt/cuda/bin/compute-sanitizer", local.sanitizerPath)
        assertEquals("/opt/cuda/bin/ncu", local.ncuPath)
        assertEquals(120, local.toolTimeoutSeconds)
        assertTrue(local.transferRemoteFiles)

        val clion = state.profiles[1]
        assertEquals(ToolchainKind.CLION_SSH_DEFAULT, clion.kind)
        assertEquals("/opt/cuda/bin/nvcc", clion.nvccPath)
        assertEquals("sm_90", clion.gpuArch)

        // Legacy accessors mirror the selected profile.
        assertEquals("/opt/cuda/bin/nvcc", state.nvccPath)
        assertEquals("sm_90", state.gpuArch)
        assertEquals(120, state.toolTimeoutSeconds)
    }

    @Test
    fun `keeps persisted v2 profiles and the selected id`() {
        val settings = GpuDevSettings()
        settings.loadState(
            GpuDevSettings.State(
                schemaVersion = GpuDevSettings.State.CURRENT_SCHEMA_VERSION,
                profiles = mutableListOf(
                    ToolchainProfile(id = "local", name = "Local", kind = ToolchainKind.LOCAL),
                    ToolchainProfile(
                        id = "gpu",
                        name = "GPU box",
                        kind = ToolchainKind.CLION_SSH_DEFAULT,
                        nvccPath = "/remote/nvcc"
                    )
                ),
                selectedProfileId = "gpu"
            )
        )

        val state = settings.state
        assertEquals(2, state.profiles.size)
        assertEquals("gpu", state.selectedProfileId)
        assertEquals("/remote/nvcc", state.selectedProfile().nvccPath)
        assertEquals("/remote/nvcc", state.nvccPath)
    }

    @Test
    fun `repairs a stale selected id to the first profile`() {        val settings = GpuDevSettings()
        settings.loadState(
            GpuDevSettings.State(
                schemaVersion = GpuDevSettings.State.CURRENT_SCHEMA_VERSION,
                profiles = mutableListOf(ToolchainProfile(id = "only", name = "Only")),
                selectedProfileId = "missing"
            )
        )

        val state = settings.state
        assertEquals("only", state.selectedProfileId)
        assertEquals("only", state.selectedProfile().id)
        assertEquals("only", state.profile(null)?.id)
        assertNull(state.profile("missing"))
    }

    @Test
    fun `round-trips v2 profiles through the IntelliJ state serializer`() {
        val state = GpuDevSettings.State(
            schemaVersion = GpuDevSettings.State.CURRENT_SCHEMA_VERSION,
            profiles = mutableListOf(
                ToolchainProfile(id = "local", name = "Local", kind = ToolchainKind.LOCAL),
                ToolchainProfile(
                    id = "remote",
                    name = "GPU box",
                    kind = ToolchainKind.PLUGIN_SSH_SHARED_FS,
                    nvccPath = "/remote/bin/nvcc",
                    gpuArch = "sm_90",
                    toolTimeoutSeconds = 45,
                    remote = ToolchainRemoteSettings(host = "gpu.example", port = 2222, user = "alice"),
                    mapping = ToolchainMappingSettings(
                        mode = PathMappingMode.PREFIX_PAIR,
                        localRoot = "/local/workspace",
                        remoteRoot = "/remote/workspace"
                    )
                )
            ),
            selectedProfileId = "remote"
        )

        val element = XmlSerializer.serialize(state)
        val restored = XmlSerializer.deserialize(element, GpuDevSettings.State::class.java)

        assertEquals(state.profiles, restored.profiles)
        assertEquals("remote", restored.selectedProfileId)
        assertEquals(GpuDevSettings.State.CURRENT_SCHEMA_VERSION, restored.schemaVersion)
    }
}
