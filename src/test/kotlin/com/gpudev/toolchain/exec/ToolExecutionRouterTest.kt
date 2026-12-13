/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

import com.gpudev.toolchain.settings.GpuDevSettings
import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.toolchain.settings.ToolchainProfile
import com.gpudev.toolchain.settings.ToolchainRemoteSettings
import com.intellij.openapi.project.Project
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import com.gpudev.hostkit.remote.ToolInvocation
import com.gpudev.hostkit.remote.ToolResult

class ToolExecutionRouterTest {

    @Test
    fun `routes local profiles to the local adapter`() {
        val local = FakeAdapter()
        val remote = FakeAdapter()
        val project = mockk<Project>(relaxed = true)
        val router = ToolExecutionRouter(local, { remote }, { state(ToolchainProfile(id = "local", kind = ToolchainKind.LOCAL)) })

        assertSame(local, router.adapter(project))
    }

    @Test
    fun `routes CLion profiles through the CLion adapter with a local fallback`() {
        val local = FakeAdapter()
        val remote = FakeAdapter()
        val project = mockk<Project>(relaxed = true)
        val profile = ToolchainProfile(id = "clion", kind = ToolchainKind.CLION_SSH_DEFAULT)
        val available = ToolExecutionRouter(local, { remote }, { state(profile) })
        val unavailable = ToolExecutionRouter(local, { null }, { state(profile) })

        assertSame(remote, available.adapter(project))
        assertSame(local, unavailable.adapter(project))
    }

    @Test
    fun `routes plugin SSH profiles to the plugin transport`() {
        val project = mockk<Project>(relaxed = true)
        val profile = ToolchainProfile(
            id = "plugin",
            kind = ToolchainKind.PLUGIN_SSH_SHARED_FS,
            remote = ToolchainRemoteSettings(host = "gpu.example")
        )
        val router = ToolExecutionRouter(FakeAdapter(), { null }, { state(profile) })

        assertTrue(router.adapter(project) is RemoteToolExecutionAdapter)
    }

    @Test
    fun `falls back to local when a plugin SSH profile has no host`() {
        val local = FakeAdapter()
        val project = mockk<Project>(relaxed = true)
        val profile = ToolchainProfile(id = "plugin", kind = ToolchainKind.PLUGIN_SSH_SHARED_FS)
        val router = ToolExecutionRouter(local, { null }, { state(profile) })

        assertSame(local, router.adapter(project))
    }

    private fun state(profile: ToolchainProfile): GpuDevSettings.State =
        GpuDevSettings.State(profiles = mutableListOf(profile), selectedProfileId = profile.id)

    private class FakeAdapter : ToolExecutionAdapter {
        override fun resolve(configuredPath: String, vararg names: String): String? = null
        override fun execute(invocation: ToolInvocation, timeoutMs: Int, transferFiles: Boolean): ToolResult =
            ToolResult(0, "", "", false)
        override fun localPath(toolchainPath: String): String = toolchainPath
    }
}
