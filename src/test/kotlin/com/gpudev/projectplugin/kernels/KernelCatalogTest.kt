/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.kernels

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Tests for [KernelCatalog]: parsing, the exact schema checks and the ordered kernel-name matcher.
 * Every failure path must return [KernelCatalogResult.Failed] and never throw.
 */
class KernelCatalogTest {

    @Test
    fun `loads valid template payload`() {
        val result = KernelCatalog.parse(TEMPLATE_PAYLOAD)
        assertTrue(result is KernelCatalogResult.Ok, "expected Ok, got $result")
        val catalog = (result as KernelCatalogResult.Ok).catalog
        assertEquals(listOf("kernels/**/*.cu", "kernels/**/*.cuh"), catalog.sources)
        assertEquals(listOf("build/bin/example-runner"), catalog.artifacts)
        assertEquals(2, catalog.patterns.size)
        assertEquals("gemm_f16_tiled_kernel|q4k_matvec_kernel", catalog.patterns[0].regex)
        assertEquals("kernels/common", catalog.patterns[0].source)
    }

    @Test
    fun `first matching pattern wins`() {
        val catalog = parseOk(
            """
            {
              "sources": [],
              "artifacts": [],
              "patterns": [
                { "regex": "q4k_.*", "source": "first" },
                { "regex": "q4k_matvec_kernel", "source": "second" }
              ]
            }
            """.trimIndent()
        )
        assertEquals(KernelMatch("first", 0), catalog.match("q4k_matvec_kernel"))
    }

    @Test
    fun `later pattern is returned when earlier ones do not match`() {
        val catalog = parseOk(TEMPLATE_PAYLOAD)
        assertEquals(KernelMatch("kernels/attention", 1), catalog.match("attention_fwd_sm80"))
    }

    @Test
    fun `canonical demangled name matches by substring`() {
        val catalog = parseOk(TEMPLATE_PAYLOAD)
        val canonical = "void gemm_f16_tiled_kernel<float, 128>(Params const&)"
        assertEquals(KernelMatch("kernels/common", 0), catalog.match(canonical))
    }

    @Test
    fun `simple name fallback matches anchored patterns`() {
        val catalog = parseOk(
            """
            {
              "sources": [],
              "artifacts": [],
              "patterns": [{ "regex": "^my_kernel$", "source": "kernels" }]
            }
            """.trimIndent()
        )
        assertEquals(KernelMatch("kernels", 0), catalog.match("void ns::my_kernel<float, 8>(Params const&)"))
        assertNull(catalog.match("void ns::other_kernel<float, 8>(Params const&)"))
    }

    @Test
    fun `non matching kernel returns null`() {
        val catalog = parseOk(TEMPLATE_PAYLOAD)
        assertNull(catalog.match("softmax_kernel"))
        assertNull(catalog.match(""))
        assertNull(catalog.match("   "))
    }

    @Test
    fun `catalog with no patterns matches nothing`() {
        val catalog = parseOk("""{ "sources": [], "artifacts": [], "patterns": [] }""")
        assertNull(catalog.match("gemm_f16_tiled_kernel"))
    }

    @Test
    fun `regex compile failure is reported and never thrown`() {
        val result = KernelCatalog.parse(
            """
            {
              "sources": [],
              "artifacts": [],
              "patterns": [{ "regex": "[", "source": "kernels" }]
            }
            """.trimIndent()
        )
        val errors = assertFailed(result)
        assertTrue(errors.any { it.contains("patterns[0].regex") }, errors.toString())
    }

    @Test
    fun `missing fields are rejected`() {
        assertFailed(KernelCatalog.parse("""{ "artifacts": [], "patterns": [] }"""))
        assertFailed(KernelCatalog.parse("""{ "sources": [], "patterns": [] }"""))
        assertFailed(KernelCatalog.parse("""{ "sources": [], "artifacts": [] }"""))
        assertFailed(KernelCatalog.parse("""{ "sources": [], "artifacts": [], "patterns": [{}] }"""))
    }

    @Test
    fun `blank fields are rejected`() {
        assertFailed(KernelCatalog.parse("""{ "sources": [" "], "artifacts": [], "patterns": [] }"""))
        assertFailed(KernelCatalog.parse("""{ "sources": [], "artifacts": [""], "patterns": [] }"""))
        val result = KernelCatalog.parse(
            """
            {
              "sources": [],
              "artifacts": [],
              "patterns": [{ "regex": " ", "source": "kernels" }]
            }
            """.trimIndent()
        )
        val errors = assertFailed(result)
        assertTrue(errors.any { it.contains("patterns[0].regex") }, errors.toString())
        val noSource = assertFailed(
            KernelCatalog.parse(
                """
                {
                  "sources": [],
                  "artifacts": [],
                  "patterns": [{ "regex": "x", "source": "" }]
                }
                """.trimIndent()
            )
        )
        assertTrue(noSource.any { it.contains("patterns[0].source") }, noSource.toString())
    }

    @Test
    fun `wrong types are rejected`() {
        val errors = assertFailed(
            KernelCatalog.parse(
                """
                {
                  "sources": "kernels/**/*.cu",
                  "artifacts": [42],
                  "patterns": [{ "regex": 1, "source": "kernels" }]
                }
                """.trimIndent()
            )
        )
        assertTrue(errors.any { it.startsWith("sources") }, errors.toString())
        assertTrue(errors.any { it.startsWith("artifacts[0]") }, errors.toString())
        assertTrue(errors.any { it.startsWith("patterns[0].regex") }, errors.toString())
        assertFailed(KernelCatalog.parse("""{ "sources": [], "artifacts": [], "patterns": ["x"] }"""))
        assertFailed(KernelCatalog.parse("""{ "sources": [], "artifacts": [], "patterns": {} }"""))
    }

    @Test
    fun `wrong root type is rejected`() {
        assertFailed(KernelCatalog.parse("[]"))
        assertFailed(KernelCatalog.parse("\"kernels\""))
        assertFailed(KernelCatalog.parse("42"))
    }

    @Test
    fun `malformed and blank json is rejected`() {
        assertFailed(KernelCatalog.parse("{ not json"))
        assertFailed(KernelCatalog.parse(""))
        assertFailed(KernelCatalog.parse("   "))
    }

    @Test
    fun `simple name strips nested template arguments and scope`() {
        assertEquals(
            "my_kernel",
            simpleName("void kernels::detail::my_kernel<std::pair<int, float>, 8>(Params const&)")
        )
        assertEquals("plain", simpleName("plain"))
    }

    private fun parseOk(text: String): KernelCatalog = when (val result = KernelCatalog.parse(text)) {
        is KernelCatalogResult.Ok -> result.catalog
        is KernelCatalogResult.Failed -> throw AssertionError("expected Ok, got $result")
    }

    private fun assertFailed(result: KernelCatalogResult): List<String> {
        assertTrue(result is KernelCatalogResult.Failed, "expected Failed, got $result")
        return (result as KernelCatalogResult.Failed).errors
    }

    private companion object {
        val TEMPLATE_PAYLOAD = """
            {
              "sources": ["kernels/**/*.cu", "kernels/**/*.cuh"],
              "artifacts": ["build/bin/example-runner"],
              "patterns": [
                { "regex": "gemm_f16_tiled_kernel|q4k_matvec_kernel", "source": "kernels/common" },
                { "regex": "attention_.*_sm(80|90)", "source": "kernels/attention" }
              ]
            }
        """.trimIndent()
    }
}
