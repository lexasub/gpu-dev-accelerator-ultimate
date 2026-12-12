/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

import com.gpudev.toolchain.nvcc.CudaKnownLocations
import com.gpudev.toolchain.vulkan.VulkanKnownLocations
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Shell-level regression for the remote probe: a tool directory must not be mistaken for the
 * executable. `test -x` is true for a searchable directory, so the probe must require `-f` too.
 *
 * The probe strings are exercised through `/bin/sh`, not just string-matched, so the check order
 * that produced `/opt/cuda/compute-sanitizer` is covered end to end.
 */
class RemoteProbeRegularFileTest {

    @Test
    fun `CUDA and Vulkan probes skip a tool directory and find the nested executable`() {
        assumeFalse(isWindows(), "POSIX shell required")

        val tempDir = File.createTempFile("gpudev-probe-", "").apply {
            delete()
            mkdirs()
        }
        try {
            val cudaChecks = CudaKnownLocations.probeParts(listOf(TOOL)).checks
            val vulkanChecks = VulkanKnownLocations.probeParts(listOf(TOOL)).checks

            listOf(cudaChecks, vulkanChecks).forEach { checks ->
                assertTrue(
                    checks.contains("[ -f \"\$d/bin/$TOOL\" ] && [ -x \"\$d/bin/$TOOL\" ]"),
                    "bin shape must require a regular executable file: $checks"
                )
                assertTrue(
                    checks.contains("[ -f \"\$d/$TOOL\" ] && [ -x \"\$d/$TOOL\" ]"),
                    "root shape must require a regular executable file: $checks"
                )
                assertTrue(
                    checks.contains("[ -f \"\$d/$TOOL/$TOOL\" ] && [ -x \"\$d/$TOOL/$TOOL\" ]"),
                    "nested shape must require a regular executable file: $checks"
                )
            }

            // Case A: the requested tree; bin/ wins the documented precedence.
            val withBin = File(tempDir, "with-bin").apply { mkdirs() }
            createToolTree(withBin, withBinScript = true)
            listOf(cudaChecks, vulkanChecks).forEach { checks ->
                assertEquals(
                    File(withBin, "bin/$TOOL").absolutePath,
                    probe(checks, withBin),
                    "bin/$TOOL should win over the tool directory"
                )
            }

            // Case B: no bin/ candidate, so only the directory and its nested executable remain.
            // The pre-fix probe returned the directory here.
            val nestedOnly = File(tempDir, "nested-only").apply { mkdirs() }
            createToolTree(nestedOnly, withBinScript = false)
            listOf(cudaChecks, vulkanChecks).forEach { checks ->
                val output = probe(checks, nestedOnly)
                assertEquals(
                    File(nestedOnly, "$TOOL/$TOOL").absolutePath,
                    output,
                    "probe must return the nested executable"
                )
                assertNotEquals(
                    File(nestedOnly, TOOL).absolutePath,
                    output,
                    "probe must not return the tool directory"
                )
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun createToolTree(root: File, withBinScript: Boolean) {
        val toolDirectory = File(root, TOOL).apply { mkdirs() }
        executableFile(File(toolDirectory, TOOL))
        if (withBinScript) {
            val bin = File(root, "bin").apply { mkdirs() }
            executableFile(File(bin, TOOL))
        }
    }

    private fun executableFile(file: File) {
        file.writeText("#!/bin/sh\nexit 0\n")
        assertTrue(file.setExecutable(true, false), "could not mark ${file.path} executable")
    }

    private fun probe(checks: String, root: File): String {
        val command = "for d in ${shellQuote(root.absolutePath)}; do $checks; done"
        val process = ProcessBuilder("/bin/sh", "-c", command)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().readText().trim()
        assertTrue(process.waitFor(10, TimeUnit.SECONDS), "probe timed out")
        return output
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private fun isWindows(): Boolean =
        System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)

    private companion object {
        const val TOOL = "tool"
    }
}
