/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.kernels

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** Tests for [KernelSourceResolver] and the pure [globToRegex] helper. */
class KernelSourceResolverTest {

    @TempDir
    lateinit var projectRoot: Path

    @Test
    fun `matched relative source resolves and exists`() {
        val file = projectRoot.resolve("kernels/common/gemm.cu")
        Files.createDirectories(file.parent)
        Files.writeString(file, "// kernel")
        val catalog = catalogWith(source = "kernels/common/gemm.cu")

        val result = KernelSourceResolver.resolve(catalog, "gemm_f16_tiled_kernel", projectRoot)

        assertTrue(result is KernelSourceResult.Ok, "expected Ok, got $result")
        val ok = result as KernelSourceResult.Ok
        assertEquals("kernels/common/gemm.cu", ok.source)
        assertEquals(file, ok.absoluteSource)
        assertTrue(ok.exists)
        assertEquals(0, ok.patternIndex)
    }

    @Test
    fun `matched relative source that is missing reports exists false`() {
        val catalog = catalogWith(source = "kernels/common/missing.cu")

        val result = KernelSourceResolver.resolve(catalog, "gemm_f16_tiled_kernel", projectRoot)

        assertTrue(result is KernelSourceResult.Ok, "expected Ok, got $result")
        val ok = result as KernelSourceResult.Ok
        assertEquals("kernels/common/missing.cu", ok.source)
        assertEquals(projectRoot.resolve("kernels/common/missing.cu"), ok.absoluteSource)
        assertFalse(ok.exists)
    }

    @Test
    fun `glob source is not guessed`() {
        val catalog = catalogWith(source = "kernels/**/*.cu")
        Files.createDirectories(projectRoot.resolve("kernels/sub"))

        val result = KernelSourceResolver.resolve(catalog, "gemm_f16_tiled_kernel", projectRoot)

        assertTrue(result is KernelSourceResult.Ok, "expected Ok, got $result")
        val ok = result as KernelSourceResult.Ok
        assertEquals("kernels/**/*.cu", ok.source)
        assertNull(ok.absoluteSource)
        assertFalse(ok.exists)
        assertEquals(0, ok.patternIndex)
    }

    @Test
    fun `all glob characters prevent guessing`() {
        for (source in listOf("kernels/*.cu", "kernels/kernel?.cu", "kernels/[ab].cu")) {
            val result = KernelSourceResolver.resolve(catalogWith(source = source), "gemm_f16_tiled_kernel", projectRoot)
            val ok = result as KernelSourceResult.Ok
            assertNull(ok.absoluteSource, source)
            assertFalse(ok.exists, source)
        }
    }

    @Test
    fun `source with glob is not guessed even when a matching file exists`() {
        val file = projectRoot.resolve("kernels/common/gemm.cu")
        Files.createDirectories(file.parent)
        Files.writeString(file, "// kernel")
        val catalog = catalogWith(source = "kernels/**/*.cu")

        val result = KernelSourceResolver.resolve(catalog, "gemm_f16_tiled_kernel", projectRoot)

        assertTrue(result is KernelSourceResult.Ok, "expected Ok, got $result")
        val ok = result as KernelSourceResult.Ok
        assertEquals("kernels/**/*.cu", ok.source)
        assertNull(ok.absoluteSource)
        assertFalse(ok.exists)
    }

    @Test
    fun `overlapping patterns resolve through first match`() {
        val catalog = KernelCatalog.parse(
            """
            {
              "sources": [],
              "artifacts": [],
              "patterns": [
                { "regex": "gemm_.*", "source": "kernels/first.cu" },
                { "regex": "gemm_f16_tiled_kernel", "source": "kernels/second.cu" }
              ]
            }
            """.trimIndent()
        ) as KernelCatalogResult.Ok

        val result = KernelSourceResolver.resolve(catalog.catalog, "gemm_f16_tiled_kernel", projectRoot)

        val ok = result as KernelSourceResult.Ok
        assertEquals("kernels/first.cu", ok.source)
        assertEquals(0, ok.patternIndex)
    }

    @Test
    fun `unresolved kernel name keeps the requested name`() {
        val result = KernelSourceResolver.resolve(catalogWith(), "softmax_kernel", projectRoot)

        assertEquals(KernelSourceResult.Unresolved("softmax_kernel"), result)
    }

    @Test
    fun `pattern index comes from the catalog match`() {
        val catalog = KernelCatalog.parse(
            """
            {
              "sources": [],
              "artifacts": [],
              "patterns": [
                { "regex": "never_matches", "source": "kernels/a.cu" },
                { "regex": "attention_.*", "source": "kernels/attention.cu" }
              ]
            }
            """.trimIndent()
        ) as KernelCatalogResult.Ok

        val result = KernelSourceResolver.resolve(catalog.catalog, "attention_fwd_sm80", projectRoot)

        val ok = result as KernelSourceResult.Ok
        assertEquals(1, ok.patternIndex)
        assertEquals("kernels/attention.cu", ok.source)
    }

    @Test
    fun `single star does not cross slash`() {
        val regex = globToRegex("kernels/*.cu")

        assertTrue(regex.matches("kernels/gemm.cu"))
        assertFalse(regex.matches("kernels/sub/gemm.cu"))
        assertFalse(regex.matches("kernels/sub/deep/gemm.cu"))
    }

    @Test
    fun `double star crosses slash`() {
        val regex = globToRegex("kernels/**/*.cuh")

        assertTrue(regex.matches("kernels/common/kernel.cuh"))
        assertTrue(regex.matches("kernels/a/b/c/kernel.cuh"))
        assertTrue(regex.matches("kernels/kernel.cuh"))
        assertFalse(regex.matches("other/common/kernel.cuh"))
        assertFalse(regex.matches("kernels/common/kernel.cu"))
    }

    @Test
    fun `double star slash matches zero directories`() {
        val regex = globToRegex("kernels/**/gemm.cu")

        assertTrue(regex.matches("kernels/gemm.cu"))
        assertTrue(regex.matches("kernels/nested/gemm.cu"))
        assertTrue(matchesGlob("gemm.cu", "**/gemm.cu"))
        assertFalse(regex.matches("kernels/gemm.cu.bak"))
    }

    @Test
    fun `negated character class excludes its listed characters`() {
        val regex = globToRegex("kernels/kernel[!0-9].cu")

        assertTrue(regex.matches("kernels/kernelA.cu"))
        assertFalse(regex.matches("kernels/kernel5.cu"))
        assertFalse(regex.matches("kernels/kernel/.cu"))
    }

    @Test
    fun `glob matching is case sensitive`() {
        val regex = globToRegex("kernels/**/*.cu")

        assertTrue(regex.matches("kernels/common/Gemm.cu"))
        assertFalse(regex.matches("KERNELS/common/gemm.cu"))
        assertFalse(matchesGlob("kernels/Gemm.CU", "kernels/Gemm.cu"))
    }

    @Test
    fun `question mark and character classes match one non slash`() {
        val regex = globToRegex("kernels/**/kernel[!_].cu")

        assertTrue(regex.matches("kernels/kernelA.cu"))
        assertTrue(matchesGlob("kernels/a/b/kernel?.cu", "kernels/**/kernel?.cu"))
        assertFalse(regex.matches("kernels/kernel_.cu"))
        assertFalse(matchesGlob("kernels/a/b/kernel?.cu", "kernels/**/kernel.cu"))
    }

    @Test
    fun `regex metacharacters in glob are literal`() {
        val regex = globToRegex("build/bin/example-runner+(v1).bin")

        assertTrue(regex.matches("build/bin/example-runner+(v1).bin"))
        assertFalse(regex.matches("build/bin/example-runnerv.bin"))
    }

    private fun catalogWith(source: String = "kernels/common"): KernelCatalog {
        val quoted = source.replace("\\", "\\\\").replace("\"", "\\\"")
        val result = KernelCatalog.parse(
            """
            {
              "sources": [],
              "artifacts": [],
              "patterns": [{ "regex": "gemm_f16_tiled_kernel", "source": "$quoted" }]
            }
            """.trimIndent()
        )
        check(result is KernelCatalogResult.Ok) { "expected Ok, got $result" }
        return result.catalog
    }
}
