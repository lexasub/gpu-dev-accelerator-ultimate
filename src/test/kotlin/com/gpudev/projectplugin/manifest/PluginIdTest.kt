/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.manifest

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PluginIdTest {

    @Test
    fun `accepts lowercase ids with digits and hyphens`() {
        val valid = listOf("ab", "gpu-dev", "gpu2", "a-b-c", "0plugin", "x".repeat(32))
        for (id in valid) {
            assertTrue(PluginId.isValid(id), "expected '$id' to be a valid id")
        }
    }

    @Test
    fun `rejects ids that are too short or too long`() {
        assertFalse(PluginId.isValid(""))
        assertFalse(PluginId.isValid("a"))
        assertFalse(PluginId.isValid("x".repeat(33)))
    }

    @Test
    fun `rejects uppercase separators and whitespace`() {
        val invalid = listOf("GPU", "gpu_dev", "gpu.dev", "-gpu", " gpu", "gpu ", "gpu/demo", "gpu!", "юникод")
        for (id in invalid) {
            assertFalse(PluginId.isValid(id), "expected '$id' to be rejected")
        }
    }

    @Test
    fun `exposes the documented pattern`() {
        assertTrue(PluginId.PATTERN.pattern.contains("[a-z0-9][a-z0-9-]{1,31}"))
    }
}
