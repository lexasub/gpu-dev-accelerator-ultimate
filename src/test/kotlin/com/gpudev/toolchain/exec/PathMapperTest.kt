/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

import com.gpudev.toolchain.settings.PathMappingMode
import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.toolchain.settings.ToolchainMappingSettings
import com.gpudev.toolchain.settings.ToolchainProfile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import com.gpudev.toolchain.ToolchainResolver
import com.gpudev.hostkit.remote.IdentityPathMapper
import com.gpudev.hostkit.remote.PrefixPathMapper

class PathMapperTest {

    @Test
    fun `identity normalizes separators trailing slashes and dot segments`() {
        val mapper = IdentityPathMapper()

        assertEquals("/home/user/project/kernel.cu", mapper.toRemote("\\home\\user\\project\\kernel.cu"))
        assertEquals("/home/user/project", mapper.toRemote("/home/user/project/"))
        assertEquals("/home/user/kernel.cu", mapper.toRemote("/home/user/tmp/../kernel.cu"))
        assertEquals("/home/user/kernel.cu", mapper.toLocal("/home/user/./kernel.cu"))
        assertNull(mapper.toRemote("   "))
        assertTrue(mapper.isSharedFs())
    }

    @Test
    fun `identity tolerates windows local paths`() {
        val mapper = IdentityPathMapper()

        assertEquals("C:/work/project/kernel.cu", mapper.toRemote("C:\\work\\project\\kernel.cu"))
        assertEquals("C:/kernel.cu", mapper.toLocal("C:\\work\\..\\kernel.cu"))
    }

    @Test
    fun `prefix maps both directions and honors the root boundary`() {
        val mapper = PrefixPathMapper("/local/workspace", "/remote/workspace")

        assertEquals("/remote/workspace/kernels/k.cu", mapper.toRemote("/local/workspace/kernels/k.cu"))
        assertEquals("/local/workspace/kernels/k.cu", mapper.toLocal("/remote/workspace/kernels/k.cu"))
        assertEquals("/remote/workspace", mapper.toRemote("/local/workspace/"))
        assertNull(mapper.toRemote("/local/workspace-other/k.cu"))
        assertNull(mapper.toLocal("/remote/other/k.cu"))
        assertTrue(mapper.isSharedFs())
    }

    @Test
    fun `prefix resolves parent segments before matching`() {
        val mapper = PrefixPathMapper("/local/workspace", "/remote/workspace")

        assertEquals("/remote/workspace/kernels/k.cu", mapper.toRemote("/local/workspace/kernels/../kernels/k.cu"))
        assertNull(mapper.toRemote("/local/workspace/../etc/passwd"))
    }

    @Test
    fun `prefix maps windows local roots and can ignore local case`() {
        val sensitive = PrefixPathMapper("C:\\work\\proj", "/mnt/proj")
        assertEquals("/mnt/proj/src/k.cu", sensitive.toRemote("C:\\work\\proj\\src\\k.cu"))
        assertNull(sensitive.toRemote("c:/WORK/proj/src/k.cu"))

        val insensitive = PrefixPathMapper("C:\\work\\proj", "/mnt/proj", caseSensitive = false)
        assertEquals("/mnt/proj/src/k.cu", insensitive.toRemote("c:/WORK/proj/src/k.cu"))
    }

    @Test
    fun `prefix maps a windows drive root and ignores drive letter case when insensitive`() {
        val sensitive = PrefixPathMapper("C:\\", "/drive")
        assertEquals("/drive/kernels/k.cu", sensitive.toRemote("C:\\kernels\\k.cu"))
        assertNull(sensitive.toRemote("c:\\kernels\\k.cu"))

        val insensitive = PrefixPathMapper("C:\\", "/drive", caseSensitive = false)
        assertEquals("/drive/KERNELS/K.CU", insensitive.toRemote("c:\\KERNELS\\K.CU"))
    }

    @Test
    fun `prefix maps the roots themselves in both directions`() {
        val posix = PrefixPathMapper("/ws", "/remote/ws")
        assertEquals("/remote/ws", posix.toRemote("/ws"))
        assertEquals("/remote/ws", posix.toRemote("/ws/"))
        assertEquals("/ws", posix.toLocal("/remote/ws"))

        val windows = PrefixPathMapper("C:\\", "/drive", caseSensitive = false)
        assertEquals("/drive", windows.toRemote("c:\\"))
    }

    @Test
    fun `prefix rejects siblings that only share the root text`() {
        val posix = PrefixPathMapper("/ws", "/remote/ws")
        assertNull(posix.toRemote("/ws2/k.cu"))
        assertNull(posix.toRemote("/ws-old/k.cu"))
        assertNull(posix.toRemote("/ws/../ws2/k.cu"))
        assertNull(posix.toLocal("/remote/ws2/k.cu"))

        val windows = PrefixPathMapper("C:\\work", "/mnt/work", caseSensitive = false)
        assertNull(windows.toRemote("c:/WORK2/k.cu"))
    }

    @Test
    fun `prefix round-trips local paths through remote and back`() {
        val posix = PrefixPathMapper("/local/ws", "/remote/ws")
        val remote = posix.toRemote("/local/ws/kernels/../kernels/k.cu")
        assertEquals("/remote/ws/kernels/k.cu", remote)
        assertEquals("/local/ws/kernels/k.cu", posix.toLocal(remote!!))

        val windows = PrefixPathMapper("C:\\work\\proj", "/mnt/proj", caseSensitive = false)
        val windowsRemote = windows.toRemote("c:\\WORK\\proj\\src\\k.cu")
        assertEquals("/mnt/proj/src/k.cu", windowsRemote)
        assertEquals("C:/work/proj/src/k.cu", windows.toLocal(windowsRemote!!))
    }

    @Test
    fun `resolver keeps local profiles on identity mapping`() {
        val local = ToolchainProfile(
            kind = ToolchainKind.LOCAL,
            mapping = ToolchainMappingSettings(mode = PathMappingMode.PREFIX_PAIR, localRoot = "/a", remoteRoot = "/b")
        )

        assertTrue(ToolchainResolver.mapperFor(local) is IdentityPathMapper)
    }

    @Test
    fun `resolver builds prefix mapping for remote profiles with a project-root fallback`() {
        val remote = ToolchainProfile(
            kind = ToolchainKind.CLION_SSH_DEFAULT,
            mapping = ToolchainMappingSettings(
                mode = PathMappingMode.PREFIX_PAIR,
                localRoot = "/local",
                remoteRoot = "/remote"
            )
        )

        val mapper = ToolchainResolver.mapperFor(remote)
        assertTrue(mapper is PrefixPathMapper)
        assertEquals("/remote/x", mapper.toRemote("/local/x"))

        val fallback = ToolchainResolver.mapperFor(
            remote.deepCopy().apply { mapping.localRoot = "" },
            localRootFallback = "/fallback"
        )
        assertEquals("/remote/x", fallback.toRemote("/fallback/x"))

        val identity = ToolchainResolver.mapperFor(remote.deepCopy().apply { mapping.remoteRoot = "" })
        assertTrue(identity is IdentityPathMapper)
    }
}
