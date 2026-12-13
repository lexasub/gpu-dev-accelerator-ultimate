/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.hostkit.remote

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PathMappingTest {

    @Test
    fun `root path itself maps when configured roots end with a separator`() {
        val mapper = PrefixPathMapper("/ws/", "/remote/ws/")

        assertEquals("/remote/ws", mapper.toRemote("/ws"))
        assertEquals("/remote/ws", mapper.toRemote("/ws/"))
        assertEquals("/ws", mapper.toLocal("/remote/ws"))
        assertEquals("/ws", mapper.toLocal("/remote/ws/"))
    }

    @Test
    fun `a bare root slash maps absolute paths and resolves to the other root`() {
        val localRoot = PrefixPathMapper("/", "/remote")
        assertEquals("/remote", localRoot.toRemote("/"))
        assertEquals("/remote/kernel.cu", localRoot.toRemote("/kernel.cu"))
        assertNull(localRoot.toRemote("kernel.cu"))

        val remoteRoot = PrefixPathMapper("/ws", "/")
        assertEquals("/", remoteRoot.toRemote("/ws"))
        assertEquals("/kernel.cu", remoteRoot.toRemote("/ws/kernel.cu"))
        assertEquals("/ws/kernel.cu", remoteRoot.toLocal("/kernel.cu"))
    }

    @Test
    fun `siblings sharing the root text are rejected at a deeper segment`() {
        val posix = PrefixPathMapper("/ws/", "/mnt/ws/")

        assertNull(posix.toRemote("/ws2/kernel.cu"))
        assertNull(posix.toLocal("/mnt/ws2/kernel.cu"))
        assertNull(posix.toRemote("/ws.backup/kernel.cu"))
        assertNull(posix.toLocal("/mnt/ws.backup/kernel.cu"))

        val windows = PrefixPathMapper("C:\\work\\proj", "/mnt/proj", caseSensitive = false)
        assertNull(windows.toRemote("c:\\WORK\\proj2\\kernel.cu"))
        assertNull(windows.toRemote("C:/work/proj-old/kernel.cu"))
    }

    @Test
    fun `windows backslashes and duplicate separators are normalised before matching`() {
        val mapper = PrefixPathMapper("C:\\work\\proj\\", "/mnt/proj/")

        assertEquals("/mnt/proj", mapper.toRemote("C:\\work\\proj\\"))
        assertEquals("/mnt/proj/src/kernel.cu", mapper.toRemote("C:\\work\\proj\\src\\kernel.cu"))
        assertEquals("/mnt/proj/src/kernel.cu", mapper.toRemote("C:/work/proj\\src/kernel.cu"))
        assertEquals("/mnt/proj/src/kernel.cu", mapper.toRemote("C:\\\\work\\\\proj\\\\src\\\\kernel.cu"))
        assertEquals("C:/work/proj", mapper.localRoot())
        assertEquals("/mnt/proj", mapper.remoteRoot())
    }

    @Test
    fun `segments containing dots are preserved rather than treated as relative markers`() {
        val mapper = PrefixPathMapper("/ws", "/mnt/ws")

        assertEquals("/mnt/ws/v1.2.3/lib..so", mapper.toRemote("/ws/v1.2.3/lib..so"))
        assertEquals("/mnt/ws/.config/..hidden/...", mapper.toRemote("/ws/.config/..hidden/..."))
        assertEquals("/mnt/ws/a/b", mapper.toRemote("/ws/a/./b"))
        assertEquals("/ws/.config/..hidden/...", mapper.toLocal("/mnt/ws/.config/..hidden/..."))
    }

    @Test
    fun `remote matching stays case-sensitive even when the local side ignores case`() {
        val mapper = PrefixPathMapper("D:\\Dev\\Proj", "/srv/proj", caseSensitive = false)

        assertEquals("/srv/proj/Kernel.cu", mapper.toRemote("d:\\DEV\\PROJ\\Kernel.cu"))
        assertEquals("D:/Dev/Proj/Kernel.cu", mapper.toLocal("/srv/proj/Kernel.cu"))
        assertNull(mapper.toLocal("/SRV/proj/Kernel.cu"))
        assertNull(mapper.toLocal("/srv/PROJ/Kernel.cu"))
    }
}
