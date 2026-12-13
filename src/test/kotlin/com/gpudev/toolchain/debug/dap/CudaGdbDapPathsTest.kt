/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.dap

import com.gpudev.hostkit.remote.IdentityPathMapper
import com.gpudev.hostkit.remote.PrefixPathMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Path

class CudaGdbDapPathsTest {

    private val host = "gpu.example"
    private val mapper = PrefixPathMapper("/local/ws", "/mnt/ws")

    @Test
    fun `shared filesystem launch paths map script gdb program and cwd`() {
        assertEquals(
            "/mnt/ws/.gpudev/dap/cuda_gdb_dap_adapter.py",
            CudaGdbDapPaths.adapterScript(
                mapper,
                Path.of("/local/ws/.gpudev/dap/cuda_gdb_dap_adapter.py"),
                host
            )
        )
        assertEquals("/mnt/ws/build/app", CudaGdbDapPaths.programMapper(mapper, host)("/local/ws/build/app"))
        assertEquals("/mnt/ws/build", CudaGdbDapPaths.cwdMapper(mapper, host)("/local/ws/build"))
    }

    @Test
    fun `bare commands and relative paths are left to the remote shell`() {
        assertEquals("cuda-gdb", CudaGdbDapPaths.requireRemote(mapper, "cuda-gdb", host))
        assertEquals("build/app", CudaGdbDapPaths.requireRemote(mapper, "build/app", host))
    }

    @Test
    fun `identity mapper keeps absolute paths for a same-path mount`() {
        assertEquals(
            "/usr/local/cuda/bin/cuda-gdb",
            CudaGdbDapPaths.requireRemote(IdentityPathMapper(), "/usr/local/cuda/bin/cuda-gdb", host)
        )
    }

    @Test
    fun `absolute path outside the mapping fails with an actionable message`() {
        val error = assertThrows<IllegalStateException> {
            CudaGdbDapPaths.requireRemote(mapper, "/usr/local/cuda/bin/cuda-gdb", host)
        }

        val message = error.message.orEmpty()
        assertTrue(message.contains("/usr/local/cuda/bin/cuda-gdb"))
        assertTrue(message.contains(host))
        assertTrue(message.contains("Settings | Tools | GPU Dev Accelerator"))
        assertTrue(message.contains(CudaGdbDapRemoteSupport.DOCS_PATH))
    }

    @Test
    fun `windows drive paths are absolute and posix relative paths are not`() {
        assertTrue(CudaGdbDapPaths.isAbsolutePath("/usr/bin/app"))
        assertTrue(CudaGdbDapPaths.isAbsolutePath("C:/ws/app"))
        assertTrue(CudaGdbDapPaths.isAbsolutePath("C:\\ws\\app"))
        assertFalse(CudaGdbDapPaths.isAbsolutePath("app"))
        assertFalse(CudaGdbDapPaths.isAbsolutePath("C:app"))
    }

    @Test
    fun `attach dap arguments carry only the pid and need no path mapping`() {
        val args = CudaGdbDapRequest.attachArguments(mapOf("processId" to 42))

        assertEquals(42, args["pid"])
        assertEquals(42, args["processId"])
        assertFalse(args.containsKey("program"))
        assertFalse(args.containsKey("cwd"))
    }

    @Test
    fun `remote tool keeps a host-resolved path outside the local root`() {
        assertEquals(
            "/usr/local/cuda/bin/cuda-gdb",
            CudaGdbDapPaths.remoteTool(mapper, "/usr/local/cuda/bin/cuda-gdb", host)
        )
        assertEquals(
            "/usr/local/cuda/bin/cuda-gdb",
            CudaGdbDapPaths.remoteTool(IdentityPathMapper(), "/usr/local/cuda/bin/cuda-gdb", host)
        )
        assertEquals("cuda-gdb", CudaGdbDapPaths.remoteTool(mapper, "cuda-gdb", host))
    }

    @Test
    fun `remote tool maps a path that is still below the local root`() {
        assertEquals(
            "/mnt/ws/tools/cuda-gdb",
            CudaGdbDapPaths.remoteTool(mapper, "/local/ws/tools/cuda-gdb", host)
        )
    }

    @Test
    fun `argument mapper translates only absolute paths and never throws`() {
        val map = CudaGdbDapPaths.argumentMapper(mapper)

        assertEquals("/mnt/ws/config.json", map("/local/ws/config.json"))
        assertEquals("--flag", map("--flag"))
        assertEquals("-O2", map("-O2"))
        assertEquals("relative/file", map("relative/file"))
        assertEquals("/opt/outside/config.json", map("/opt/outside/config.json"))
    }

    @Test
    fun `paths with spaces are passed through verbatim without shell quoting`() {
        assertEquals(
            "/mnt/ws/my ws/.gpudev/dap/adapter script.py",
            CudaGdbDapPaths.adapterScript(
                mapper,
                Path.of("/local/ws/my ws/.gpudev/dap/adapter script.py"),
                host
            )
        )
        assertEquals(
            "/mnt/ws/build dir/app name",
            CudaGdbDapPaths.programMapper(mapper, host)("/local/ws/build dir/app name")
        )
        assertEquals(
            "/mnt/ws/build dir",
            CudaGdbDapPaths.cwdMapper(mapper, host)("/local/ws/build dir")
        )
        assertEquals(
            "/mnt/ws/my config/run.json",
            CudaGdbDapPaths.argumentMapper(mapper)("/local/ws/my config/run.json")
        )
        assertEquals(
            "/mnt/ws/a b",
            CudaGdbDapPaths.requireRemote(mapper, "/local/ws/a b", host)
        )
        assertFalse(CudaGdbDapPaths.programMapper(mapper, host)("/local/ws/a b").contains("'"))
        assertFalse(CudaGdbDapPaths.programMapper(mapper, host)("/local/ws/a b").contains("\""))
    }

    @Test
    fun `windows local path maps to a posix remote path`() {
        val windowsMapper = PrefixPathMapper("C:\\ws", "/mnt/ws", caseSensitive = false)

        assertEquals(
            "/mnt/ws/build/app.exe",
            CudaGdbDapPaths.programMapper(windowsMapper, host)("C:\\ws\\build\\app.exe")
        )
        assertEquals(
            "/mnt/ws/build",
            CudaGdbDapPaths.cwdMapper(windowsMapper, host)("C:/ws/build")
        )
        assertEquals(
            "/mnt/ws/tools/cuda-gdb",
            CudaGdbDapPaths.remoteTool(windowsMapper, "C:\\ws\\tools\\cuda-gdb", host)
        )
        assertEquals(
            "/mnt/ws/config.json",
            CudaGdbDapPaths.argumentMapper(windowsMapper)("c:\\ws\\config.json")
        )
        assertTrue(CudaGdbDapPaths.isAbsolutePath("C:\\ws\\build\\app.exe"))
    }

    @Test
    fun `empty and blank configured paths pass through without an unmapped error`() {
        val program = CudaGdbDapPaths.programMapper(mapper, host)
        val cwd = CudaGdbDapPaths.cwdMapper(mapper, host)

        assertEquals("", program(""))
        assertEquals("", cwd(""))
        assertEquals("   ", program("   "))
        assertEquals("", CudaGdbDapPaths.requireRemote(mapper, "", host))
        assertEquals("", CudaGdbDapPaths.remoteTool(mapper, "", host))
        assertEquals("", CudaGdbDapPaths.argumentMapper(mapper)(""))
        assertEquals("", CudaGdbDapPaths.toRemoteOrNull(mapper, ""))
        assertFalse(CudaGdbDapPaths.isAbsolutePath(""))
    }

    @Test
    fun `a sibling path sharing the local root prefix is outside the project`() {
        assertNull(CudaGdbDapPaths.toRemoteOrNull(mapper, "/local/ws-other/app"))
        assertNull(CudaGdbDapPaths.toRemoteOrNull(mapper, "/local/ws/../outside/app"))
        assertEquals(
            "/local/ws-other/app",
            CudaGdbDapPaths.remoteTool(mapper, "/local/ws-other/app", host)
        )
        assertEquals(
            "/local/ws-other/config.json",
            CudaGdbDapPaths.argumentMapper(mapper)("/local/ws-other/config.json")
        )
        assertThrows<IllegalStateException> {
            CudaGdbDapPaths.requireRemote(mapper, "/local/ws/../outside/app", host)
        }
    }
}
