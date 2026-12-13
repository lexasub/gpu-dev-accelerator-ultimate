/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.dap

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class CudaGdbDapSupportTest {

    @Test
    fun `CLion refusal explains why and points at the supported alternative`() {
        val message = CudaGdbDapRemoteSupport.CLION_REFUSAL

        assertTrue(message.contains("CLion toolchain is remote"))
        assertTrue(message.contains("cuda_gdb_dap_adapter.py"))
        assertTrue(message.contains("cuda-gdb must both exist on the remote host"))
        assertTrue(message.contains("deployment"))
        assertTrue(message.contains("Plugin SSH (shared filesystem)"))
        assertTrue(message.contains("mounted at the same"))
        assertTrue(message.contains(CudaGdbDapRemoteSupport.DOCS_PATH))
    }

    @Test
    fun `missing host names the toolchain profile`() {
        assertTrue(CudaGdbDapRemoteSupport.missingHost("SSH GPU").contains("\"SSH GPU\""))
    }

    @Test
    fun `unmapped path names path host and docs`() {
        val message = CudaGdbDapRemoteSupport.unmapped("/opt/app", "gpu.example")

        assertTrue(message.contains("/opt/app"))
        assertTrue(message.contains("gpu.example"))
        assertTrue(message.contains(CudaGdbDapRemoteSupport.DOCS_PATH))
    }

    @Test
    fun `attach without a pid is rejected before the adapter starts`() {
        val error = assertThrows<IllegalStateException> { CudaGdbDapAttach.requirePid(emptyMap()) }

        val message = error.message.orEmpty()
        assertTrue(message.contains("\"pid\""))
        assertTrue(message.contains("""{"pid":4242}"""))
        assertTrue(message.contains("Select process…"))
        assertTrue(message.contains(CudaGdbProcessList.NVIDIA_SMI_QUERY))
    }

    @Test
    fun `attach pid accepts both field names and rejects invalid values`() {
        assertEquals(42, CudaGdbDapAttach.requirePid(mapOf("pid" to "42")))
        assertEquals(43, CudaGdbDapAttach.requirePid(mapOf("processId" to 43)))

        assertThrows<IllegalStateException> { CudaGdbDapAttach.requirePid(mapOf("pid" to 0)) }
        assertThrows<IllegalStateException> { CudaGdbDapAttach.requirePid(mapOf("pid" to "nope")) }
    }
}
