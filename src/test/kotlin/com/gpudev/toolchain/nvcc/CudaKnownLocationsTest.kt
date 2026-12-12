/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.nvcc

import com.gpudev.toolchain.exec.ToolExecutionAdapter
import com.gpudev.toolchain.exec.ToolInvocation
import com.gpudev.toolchain.exec.ToolResult
import com.gpudev.toolchain.settings.ToolchainProfile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files

class CudaKnownLocationsTest {

    @Test
    fun `posix roots keep the documented order`() {
        assertEquals(
            listOf(
                "/opt/cuda",
                "/usr/local/cuda",
                "/opt/cuda-12.6",
                "/usr/local/cuda-12.4",
                "/usr/lib/cuda",
                "/usr/lib/wsl/lib"
            ),
            CudaKnownLocations.roots(false, listOf("/opt/cuda-12.6", "/usr/local/cuda-12.4"))
        )
    }

    @Test
    fun `windows roots are versioned toolkit directories`() {
        assertEquals(
            listOf(
                "C:\\Program Files\\NVIDIA GPU Computing Toolkit\\CUDA\\v12.4",
                "C:\\Program Files\\NVIDIA GPU Computing Toolkit\\CUDA\\v12.2"
            ),
            CudaKnownLocations.roots(true, listOf("v12.4", "v12.2"))
        )
    }

    @Test
    fun `posix candidates cover bin, tool and tool-subdirectory layouts`() {
        val candidates = CudaKnownLocations.candidates(false, listOf("/opt/cuda"), listOf("compute-sanitizer"))

        assertEquals(
            listOf(
                "/opt/cuda/bin/compute-sanitizer",
                "/opt/cuda/compute-sanitizer",
                "/opt/cuda/compute-sanitizer/compute-sanitizer",
                "/usr/lib/cuda/bin/compute-sanitizer",
                "/usr/lib/cuda/compute-sanitizer",
                "/usr/lib/cuda/compute-sanitizer/compute-sanitizer",
                "/usr/lib/wsl/lib/bin/compute-sanitizer",
                "/usr/lib/wsl/lib/compute-sanitizer",
                "/usr/lib/wsl/lib/compute-sanitizer/compute-sanitizer"
            ).take(3),
            candidates.take(3)
        )
        assertTrue(candidates.contains("/opt/cuda/compute-sanitizer/compute-sanitizer"))
    }

    @Test
    fun `windows candidates append exe and try the bin directory first`() {
        val candidates = CudaKnownLocations.candidates(
            true,
            listOf("C:\\Program Files\\NVIDIA GPU Computing Toolkit\\CUDA\\v12.4"),
            listOf("nvcc")
        )

        assertEquals(
            "C:\\Program Files\\NVIDIA GPU Computing Toolkit\\CUDA\\v12.4\\bin\\nvcc.exe",
            candidates.first()
        )
        assertTrue(candidates.contains("C:\\Program Files\\NVIDIA GPU Computing Toolkit\\CUDA\\v12.4\\nvcc\\nvcc.exe"))
    }

    @Test
    fun `versioned directories sort numerically highest first`() {
        assertEquals(
            listOf("cuda-12.10", "cuda-12.6", "cuda-12.2", "cuda-11.8"),
            CudaKnownLocations.sortVersionedDescending(
                listOf("cuda", "cuda-11.8", "cuda-12.2", "cuda-12.10", "cuda-12.6", "not-cuda")
            )
        )
        assertEquals(
            listOf("v12.10", "v12.2"),
            CudaKnownLocations.sortVersionedDescending(listOf("v12.2", "v12.10"), windows = true)
        )
    }

    @Test
    fun `real host shape resolves nvcc from bin and compute-sanitizer from its own directory`() {
        val root = Files.createTempDirectory("gpudev-cuda-root-").toFile()
        try {
            val nvcc = File(root, "bin/nvcc").apply {
                parentFile.mkdirs()
                writeText("#!/bin/sh\n")
                setExecutable(true)
            }
            val sanitizer = File(root, "compute-sanitizer/compute-sanitizer").apply {
                parentFile.mkdirs()
                writeText("#!/bin/sh\n")
                setExecutable(true)
            }
            // The /opt/cuda/bin variant intentionally does not exist on the real host.
            assertFalse(File(root, "bin/compute-sanitizer").exists())

            val roots = listOf(root.absolutePath)

            assertEquals(nvcc.absolutePath, CudaKnownLocations.resolveInRoots(false, roots, listOf("nvcc")))
            assertEquals(
                sanitizer.absolutePath,
                CudaKnownLocations.resolveInRoots(false, roots, listOf("compute-sanitizer"))
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `remote probe is one shell command with every candidate shape`() {
        val command = commandFor(listOf("nvcc", "compute-sanitizer"))

        assertTrue(command.startsWith("for d in /opt/cuda /usr/local/cuda"))
        assertTrue(command.contains("ls -d /opt/cuda-*"))
        assertTrue(command.contains("ls -d /usr/local/cuda-*"))
        assertTrue(command.contains("sort -Vr"))
        assertTrue(command.contains("[ -x \"\$d/bin/nvcc\" ]"))
        assertTrue(command.contains("[ -x \"\$d/compute-sanitizer/compute-sanitizer\" ]"))
        assertTrue(command.contains("/usr/lib/cuda"))
        assertTrue(command.contains("/usr/lib/wsl/lib"))
    }

    @Test
    fun `remote probe runs once and parses only the first non-blank line`() {
        val commands = mutableListOf<List<String>>()
        val result = CudaKnownLocations.probeRemotely(listOf("nvcc")) { command ->
            commands += command
            ToolResult(0, "\n/opt/cuda/bin/nvcc\n/usr/local/cuda/bin/nvcc\n", "", false)
        }

        assertEquals("/opt/cuda/bin/nvcc", result)
        assertEquals(1, commands.size)
        assertEquals(listOf("sh", "-c", commandFor(listOf("nvcc"))), commands.single())
    }

    @Test
    fun `remote probe reports not found for blank output or failure`() {
        assertNull(CudaKnownLocations.probeRemotely(listOf("nvcc")) { ToolResult(0, "  \n", "", false) })
        assertNull(CudaKnownLocations.probeRemotely(listOf("nvcc")) { ToolResult(127, "", "sh: not found", false) })
        assertNull(CudaKnownLocations.probeRemotely(listOf("nvcc")) { null })
    }

    @Test
    fun `resolver precedence is explicit then cudaRoot then PATH then known locations`() {
        val profile = ToolchainProfile(id = "p", name = "P")

        profile.nvccPath = "/custom/nvcc"
        val explicit = RecordingAdapter(
            configured = mapOf("/custom/nvcc" to ResolvedTool("/custom/nvcc", ToolSource.CONFIGURED))
        )
        val explicitHit = CudaToolResolver.resolve(explicit, profile, CudaTool.NVCC, listOf("nvcc"))
        assertEquals(ResolvedTool("/custom/nvcc", ToolSource.CONFIGURED), explicitHit)
        assertEquals(listOf("/custom/nvcc" to ToolSource.CONFIGURED), explicit.calls)

        profile.nvccPath = ""
        profile.cudaRoot = "/opt/cuda"
        val derived = RecordingAdapter(
            configured = mapOf("/opt/cuda/bin/nvcc" to ResolvedTool("/opt/cuda/bin/nvcc", ToolSource.CUDA_ROOT))
        )
        val derivedHit = CudaToolResolver.resolve(derived, profile, CudaTool.NVCC, listOf("nvcc"))
        assertEquals(ResolvedTool("/opt/cuda/bin/nvcc", ToolSource.CUDA_ROOT), derivedHit)
        assertEquals(listOf("/opt/cuda/bin/nvcc" to ToolSource.CUDA_ROOT), derived.calls)

        profile.cudaRoot = ""
        val path = RecordingAdapter(path = ResolvedTool("/usr/bin/nvcc", ToolSource.PATH))
        val pathHit = CudaToolResolver.resolve(path, profile, CudaTool.NVCC, listOf("nvcc"))
        assertEquals(ResolvedTool("/usr/bin/nvcc", ToolSource.PATH), pathHit)
        assertEquals(listOf("" to ToolSource.PATH), path.calls)

        val known = RecordingAdapter(known = ResolvedTool("/opt/cuda/bin/nvcc", ToolSource.KNOWN_LOCATION))
        val knownHit = CudaToolResolver.resolve(known, profile, CudaTool.NVCC, listOf("nvcc"))
        assertEquals(ResolvedTool("/opt/cuda/bin/nvcc", ToolSource.KNOWN_LOCATION), knownHit)
    }

    @Test
    fun `an unusable explicit path falls through to the next stage`() {
        val profile = ToolchainProfile(id = "p", name = "P").apply { nvccPath = "/missing/nvcc" }
        val adapter = RecordingAdapter(path = ResolvedTool("/usr/bin/nvcc", ToolSource.PATH))

        val resolved = CudaToolResolver.resolve(adapter, profile, CudaTool.NVCC, listOf("nvcc"))

        assertEquals(ResolvedTool("/usr/bin/nvcc", ToolSource.PATH), resolved)
        assertEquals(
            listOf("/missing/nvcc" to ToolSource.CONFIGURED, "" to ToolSource.PATH),
            adapter.calls
        )
    }

    private fun commandFor(names: List<String>): String {
        val parts = CudaKnownLocations.probeParts(names)
        return "for d in ${parts.roots}; do ${parts.checks}; done"
    }

    private class RecordingAdapter(
        private val configured: Map<String, ResolvedTool> = emptyMap(),
        private val path: ResolvedTool? = null,
        private val known: ResolvedTool? = null
    ) : ToolExecutionAdapter {
        val calls = mutableListOf<Pair<String, ToolSource>>()

        override fun resolve(configuredPath: String, vararg names: String): String? = null

        override fun resolveTool(
            configuredPath: String,
            configuredSource: ToolSource,
            vararg names: String
        ): ResolvedTool? {
            calls += configuredPath to configuredSource
            return when {
                configuredPath.isNotEmpty() -> configured[configuredPath]
                path != null -> path
                else -> known
            }
        }

        override fun execute(invocation: ToolInvocation, timeoutMs: Int, transferFiles: Boolean): ToolResult =
            ToolResult(0, "", "", false)

        override fun localPath(toolchainPath: String): String? = toolchainPath
    }
}
