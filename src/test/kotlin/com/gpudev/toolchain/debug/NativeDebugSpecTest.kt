/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug

import com.gpudev.hostkit.debug.NativeDebugSpec
import com.gpudev.hostkit.debug.NativeDebuggerKind
import com.gpudev.hostkit.launch.LaunchTarget
import com.gpudev.toolchain.ResolvedToolchain
import com.gpudev.toolchain.exec.CLION_INTERACTIVE_REFUSAL
import com.gpudev.toolchain.exec.asLaunchTarget
import com.gpudev.hostkit.remote.IdentityPathMapper
import com.gpudev.hostkit.remote.PathMapper
import com.gpudev.hostkit.remote.PrefixPathMapper
import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.toolchain.settings.ToolchainProfile
import com.gpudev.toolchain.settings.ToolchainRemoteSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class NativeDebugSpecTest {

    private fun localToolchain(): ResolvedToolchain =
        ResolvedToolchain(ToolchainProfile.local(), IdentityPathMapper())

    private fun pluginSshToolchain(
        host: String = "gpu.example",
        mapper: PathMapper = IdentityPathMapper()
    ): ResolvedToolchain = ResolvedToolchain(
        ToolchainProfile(
            id = "ssh",
            name = "SSH GPU",
            kind = ToolchainKind.PLUGIN_SSH_SHARED_FS,
            remote = ToolchainRemoteSettings(host = host, user = "alice")
        ),
        mapper
    )

    private fun ready(resolution: NativeDebugSpec.Resolution): NativeDebugSpec.Resolution.Ready =
        assertInstanceOf(NativeDebugSpec.Resolution.Ready::class.java, resolution)

    private fun failure(resolution: NativeDebugSpec.Resolution): NativeDebugSpec.Resolution.Failure =
        assertInstanceOf(NativeDebugSpec.Resolution.Failure::class.java, resolution)

    @Test
    fun `local gdb launch builds cpu-side debug command`() {
        val spec = NativeDebugSpec(
            kind = NativeDebuggerKind.GDB,
            debuggerPath = "/usr/bin/gdb",
            extraArguments = "-q",
            executable = "/repo/build/vulkan_app",
            programArguments = listOf("--frames", "10"),
            workingDirectory = "/repo/build"
        )

        val result = ready(spec.resolve(localToolchain().asLaunchTarget()))

        assertEquals(
            listOf("/usr/bin/gdb", "-q", "--args", "/repo/build/vulkan_app", "--frames", "10"),
            result.request.command
        )
        assertEquals(File("/repo/build"), result.request.workDirectory)
        assertEquals("gdb: vulkan_app", result.request.title)
        assertNull(result.request.mapper)
    }

    @Test
    fun `local lldb launch uses lldb separator`() {
        val spec = NativeDebugSpec(
            kind = NativeDebuggerKind.LLDB,
            debuggerPath = "/usr/bin/lldb",
            executable = "/repo/build/vulkan_app",
            programArguments = listOf("--gpu", "amd")
        )

        val result = ready(spec.resolve(localToolchain().asLaunchTarget()))

        assertEquals(
            listOf("/usr/bin/lldb", "--", "/repo/build/vulkan_app", "--gpu", "amd"),
            result.request.command
        )
        assertEquals("lldb: vulkan_app", result.request.title)
    }

    @Test
    fun `missing executable is rejected`() {
        val spec = NativeDebugSpec(kind = NativeDebuggerKind.GDB, debuggerPath = "gdb")

        val result = failure(spec.resolve(localToolchain().asLaunchTarget()))

        assertTrue(result.message.contains("executable", ignoreCase = true))
    }

    @Test
    fun `clion ssh remote is refused for interactive debug`() {
        val toolchain = ResolvedToolchain(
            ToolchainProfile(id = "clion", name = "CLion", kind = ToolchainKind.CLION_SSH_DEFAULT),
            IdentityPathMapper()
        )
        val spec = NativeDebugSpec(executable = "/repo/app", debuggerPath = "gdb")

        val result = failure(spec.resolve(toolchain.asLaunchTarget()))

        assertEquals(CLION_INTERACTIVE_REFUSAL, result.message)
    }

    @Test
    fun `plugin ssh shared fs maps paths and wraps with ssh`() {
        val toolchain = pluginSshToolchain(
            mapper = PrefixPathMapper("/local", "/remote")
        )
        val spec = NativeDebugSpec(
            kind = NativeDebuggerKind.GDB,
            debuggerPath = "gdb",
            executable = "/local/build/vulkan_app",
            programArguments = listOf("--scene", "/local/assets/scene.gltf", "--flag"),
            workingDirectory = "/local/build"
        )

        val result = ready(spec.resolve(toolchain.asLaunchTarget()))

        assertEquals("gdb: vulkan_app @ gpu.example", result.request.title)
        assertTrue(result.request.header!!.contains("Plugin SSH backend"))
        // command is ssh -tt ... target '<remote command>'
        assertEquals("ssh", result.request.command.first())
        assertTrue(result.request.command.contains("-tt"))
        val remoteCommand = result.request.command.last()
        assertTrue(remoteCommand.contains("cd /remote/build"))
        assertTrue(remoteCommand.contains("gdb --args /remote/build/vulkan_app --scene /remote/assets/scene.gltf --flag"))
        assertTrue(result.commandDisplay.contains("/remote/build/vulkan_app"))
    }

    @Test
    fun `plugin ssh missing host is rejected`() {
        val toolchain = pluginSshToolchain(host = "")
        val spec = NativeDebugSpec(executable = "/repo/app", debuggerPath = "gdb")

        val result = failure(spec.resolve(toolchain.asLaunchTarget()))

        assertTrue(result.message.contains("host", ignoreCase = true))
    }

    @Test
    fun `unmapped absolute executable is rejected for plugin ssh`() {
        val toolchain = pluginSshToolchain(mapper = PrefixPathMapper("/local", "/remote"))
        val spec = NativeDebugSpec(executable = "/elsewhere/app", debuggerPath = "gdb")

        val result = failure(spec.resolve(toolchain.asLaunchTarget()))

        assertTrue(result.message.contains("No shared-filesystem path mapping"))
        assertTrue(result.message.contains("/elsewhere/app"))
    }

    @Test
    fun `local target keeps working directory and passes argv through unmapped`() {
        val spec = NativeDebugSpec(
            kind = NativeDebuggerKind.GDB,
            debuggerPath = "/usr/bin/gdb",
            executable = "/work/app/build/vulkan_app",
            programArguments = listOf("/mnt/elsewhere/scene.gltf", "--shader", "compute.spv"),
            workingDirectory = "  /work/app/build  "
        )

        val result = ready(spec.resolve(LaunchTarget.Local))

        assertEquals(
            listOf(
                "/usr/bin/gdb", "--args", "/work/app/build/vulkan_app",
                "/mnt/elsewhere/scene.gltf", "--shader", "compute.spv"
            ),
            result.request.command
        )
        assertEquals(File("/work/app/build"), result.request.workDirectory)
        assertNull(result.request.mapper)
    }

    @Test
    fun `unsupported target returns its reason verbatim`() {
        val reason = "This backend cannot host an interactive native debugger."
        val spec = NativeDebugSpec(executable = "/repo/build/app", debuggerPath = "gdb")

        val result = failure(spec.resolve(LaunchTarget.Unsupported(reason)))

        assertEquals(reason, result.message)
    }

    @Test
    fun `shared fs working directory outside the mapped tree is rejected`() {
        val toolchain = pluginSshToolchain(mapper = PrefixPathMapper("/local", "/remote"))
        val spec = NativeDebugSpec(
            kind = NativeDebuggerKind.GDB,
            debuggerPath = "gdb",
            executable = "/local/build/app",
            workingDirectory = "/elsewhere/build"
        )

        val result = failure(spec.resolve(toolchain.asLaunchTarget()))

        assertTrue(result.message.contains("No shared-filesystem path mapping"))
        assertTrue(result.message.contains("/elsewhere/build"))
        assertTrue(result.message.contains("gpu.example"))
    }

    @Test
    fun `blank executable is rejected and empty program arguments add no tokens`() {
        val blank = NativeDebugSpec(debuggerPath = "gdb", executable = "   ")

        val blankResult = failure(blank.resolve(LaunchTarget.Local))

        assertTrue(blankResult.message.contains("executable", ignoreCase = true))

        val minimal = NativeDebugSpec(
            kind = NativeDebuggerKind.GDB,
            debuggerPath = "/usr/bin/gdb",
            executable = "/repo/build/app"
        )

        val result = ready(minimal.resolve(LaunchTarget.Local))

        assertEquals(listOf("/usr/bin/gdb", "--args", "/repo/build/app"), result.request.command)
        assertEquals(File("/repo/build"), result.request.workDirectory)
    }
}
