/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.nvcc

import com.gpudev.hostkit.remote.ToolInvocation
import com.gpudev.hostkit.remote.ToolResult
import com.gpudev.toolchain.exec.ToolExecutionAdapter
import com.gpudev.toolchain.settings.ToolchainProfile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CudaToolResolutionTest {

    @Test
    fun `configured path is resolved with the configured source label`() {
        val profile = ToolchainProfile(id = "p", name = "P").apply { nvccPath = "/custom/nvcc" }
        val adapter = RecordingAdapter(
            hits = mapOf("/custom/nvcc" to ResolvedTool("/custom/nvcc", ToolSource.CONFIGURED))
        )

        val resolved = CudaToolResolver.resolve(adapter, profile, CudaTool.NVCC, listOf("nvcc"))

        assertEquals(ResolvedTool("/custom/nvcc", ToolSource.CONFIGURED), resolved)
        assertEquals("configured path", resolved?.source?.label)
        assertEquals(listOf("/custom/nvcc" to ToolSource.CONFIGURED), adapter.calls)
    }

    @Test
    fun `a blank configured path falls through to the resolver`() {
        val profile = ToolchainProfile(id = "p", name = "P").apply { nvccPath = "   " }
        val adapter = RecordingAdapter(path = ResolvedTool("/usr/bin/nvcc", ToolSource.PATH))

        val resolved = CudaToolResolver.resolve(adapter, profile, CudaTool.NVCC, listOf("nvcc"))

        assertEquals(ResolvedTool("/usr/bin/nvcc", ToolSource.PATH), resolved)
        assertEquals(listOf("" to ToolSource.PATH), adapter.calls)
    }

    @Test
    fun `a blank configured path with a toolkit root is derived before PATH`() {
        val profile = ToolchainProfile(id = "p", name = "P").apply {
            nvccPath = ""
            cudaRoot = "/usr/local/cuda-12.4"
        }
        val derivedPath = "/usr/local/cuda-12.4/bin/nvcc"
        val adapter = RecordingAdapter(
            hits = mapOf(derivedPath to ResolvedTool(derivedPath, ToolSource.CUDA_ROOT))
        )

        val resolved = CudaToolResolver.resolve(adapter, profile, CudaTool.NVCC, listOf("nvcc"))

        assertEquals(ResolvedTool(derivedPath, ToolSource.CUDA_ROOT), resolved)
        assertEquals("CUDA toolkit root", resolved?.source?.label)
        assertEquals(listOf(derivedPath to ToolSource.CUDA_ROOT), adapter.calls)
    }

    @Test
    fun `an unusable configured path falls through to the toolkit root`() {
        val profile = ToolchainProfile(id = "p", name = "P").apply {
            nvccPath = "/missing/nvcc"
            cudaRoot = "/usr/local/cuda-12.4"
        }
        val derivedPath = "/usr/local/cuda-12.4/bin/nvcc"
        val adapter = RecordingAdapter(
            hits = mapOf(derivedPath to ResolvedTool(derivedPath, ToolSource.CUDA_ROOT))
        )

        val resolved = CudaToolResolver.resolve(adapter, profile, CudaTool.NVCC, listOf("nvcc"))

        assertEquals(ResolvedTool(derivedPath, ToolSource.CUDA_ROOT), resolved)
        assertEquals(
            listOf("/missing/nvcc" to ToolSource.CONFIGURED, derivedPath to ToolSource.CUDA_ROOT),
            adapter.calls
        )
    }

    @Test
    fun `every tool source reports a distinct diagnostic label`() {
        val labels = ToolSource.values().map { it.label }

        assertEquals(labels.size, labels.toSet().size)
        assertTrue(labels.all { it.isNotBlank() })
        assertEquals("configured path", ToolSource.CONFIGURED.label)
        assertEquals("CUDA toolkit root", ToolSource.CUDA_ROOT.label)
        assertEquals("PATH", ToolSource.PATH.label)
    }

    /**
     * Resolves non-blank paths from [hits] (a miss returns `null`, so the chain falls through) and
     * answers PATH lookups from [path]. Records every query so tests can assert the precedence.
     */
    private class RecordingAdapter(
        private val hits: Map<String, ResolvedTool> = emptyMap(),
        private val path: ResolvedTool? = null
    ) : ToolExecutionAdapter {
        val calls = mutableListOf<Pair<String, ToolSource>>()

        override fun resolve(configuredPath: String, vararg names: String): String? = null

        override fun resolveTool(
            configuredPath: String,
            configuredSource: ToolSource,
            vararg names: String
        ): ResolvedTool? {
            calls += configuredPath to configuredSource
            return if (configuredPath.isEmpty()) path else hits[configuredPath]
        }

        override fun execute(invocation: ToolInvocation, timeoutMs: Int, transferFiles: Boolean): ToolResult =
            ToolResult(0, "", "", false)

        override fun localPath(toolchainPath: String): String? = toolchainPath
    }
}
