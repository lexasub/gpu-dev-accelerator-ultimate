/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.actions

import com.gpudev.hostkit.remote.IdentityPathMapper
import com.gpudev.toolchain.ResolvedToolchain
import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.toolchain.settings.ToolchainProfile
import com.gpudev.toolchain.settings.ToolchainRemoteSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CudaGdbMessagesTest {

    private fun resolved(profile: ToolchainProfile): ResolvedToolchain =
        ResolvedToolchain(profile, IdentityPathMapper())

    private fun remoteProfile(
        name: String = "SSH GPU",
        host: String = "gpu.example"
    ): ToolchainProfile = ToolchainProfile(
        id = "ssh",
        name = name,
        kind = ToolchainKind.PLUGIN_SSH_SHARED_FS,
        remote = ToolchainRemoteSettings(host = host, user = "alice")
    )

    @Test
    fun `clion remote refusal names the plugin SSH backend and the deployment limitation`() {
        val text = CudaGdbMessages.clionRemoteRefusal()

        assertEquals("Interactive cuda-gdb needs the plugin SSH backend", text.title)
        assertTrue(text.message.contains("CLion's deployment API only runs captured commands"))
        assertTrue(text.message.contains("\"Plugin SSH (shared filesystem)\" toolchain"))
    }

    @Test
    fun `clion remote refusal does not mention a concrete profile`() {
        val text = CudaGdbMessages.clionRemoteRefusal()

        assertFalse(text.message.contains("toolchain \""))
    }

    @Test
    fun `missing host names the profile display name and the settings path`() {
        val text = CudaGdbMessages.missingHost(resolved(remoteProfile(name = "5090 box", host = "")))

        assertEquals("Plugin SSH toolchain has no host", text.title)
        assertEquals(
            "Set the host for toolchain \"5090 box\" in Settings | Tools | GPU Dev Accelerator.",
            text.message
        )
    }

    @Test
    fun `missing host falls back to the profile id when the name is blank`() {
        val text = CudaGdbMessages.missingHost(resolved(remoteProfile(name = "", host = "")))

        assertTrue(text.message.contains("toolchain \"ssh\""))
    }

    @Test
    fun `missing host falls back to a generic name when name and id are blank`() {
        val text = CudaGdbMessages.missingHost(resolved(ToolchainProfile()))

        assertTrue(text.message.contains("toolchain \"Unnamed toolchain\""))
    }

    @Test
    fun `missing cuda-gdb on a local profile suggests PATH and settings`() {
        val text = CudaGdbMessages.missingCudaGdb(resolved(ToolchainProfile.local()))

        assertEquals("cuda-gdb not found", text.title)
        assertEquals(
            "Install the CUDA Toolkit and add cuda-gdb to PATH, or set its path in " +
                "Settings | Tools | GPU Dev Accelerator.",
            text.message
        )
    }

    @Test
    fun `missing cuda-gdb on a local profile ignores a leftover remote host`() {
        val profile = ToolchainProfile.local().apply { remote.host = "stale.example" }

        val text = CudaGdbMessages.missingCudaGdb(resolved(profile))

        assertTrue(text.message.contains("add cuda-gdb to PATH"))
        assertFalse(text.message.contains("stale.example"))
    }

    @Test
    fun `missing cuda-gdb on a remote profile names the host and the profile`() {
        val text = CudaGdbMessages.missingCudaGdb(
            resolved(remoteProfile(name = "5090 box", host = "gpu.example"))
        )

        assertEquals("cuda-gdb not found", text.title)
        assertEquals(
            "Install the CUDA Toolkit on 'gpu.example' so a non-interactive SSH shell can run " +
                "cuda-gdb, or set its path in toolchain \"5090 box\".",
            text.message
        )
    }

    @Test
    fun `missing cuda-gdb trims whitespace around the remote host`() {
        val text = CudaGdbMessages.missingCudaGdb(
            resolved(remoteProfile(host = "  gpu.example  "))
        )

        assertTrue(text.message.contains("on 'gpu.example' so"))
    }

    @Test
    fun `missing cuda-gdb on a remote profile with a blank host uses the local wording`() {
        val text = CudaGdbMessages.missingCudaGdb(resolved(remoteProfile(host = "   ")))

        assertEquals(
            "Install the CUDA Toolkit and add cuda-gdb to PATH, or set its path in " +
                "Settings | Tools | GPU Dev Accelerator.",
            text.message
        )
    }
}
