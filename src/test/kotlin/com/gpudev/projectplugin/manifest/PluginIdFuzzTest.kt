/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.manifest

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Random

/**
 * Fuzzes the plugin id rule.
 *
 * The public contract is [PluginId.isValid], but the validator and the loader both match ids with
 * [PluginId.PATTERN]. These tests pin the two to each other, so a future rewrite of `isValid` cannot
 * silently drift from the regex the rest of the code uses.
 */
class PluginIdFuzzTest {

    @Test
    fun `accepts the documented valid shapes`() {
        val accepted = listOf(
            "ab" to "two lowercase letters",
            "a1" to "letter then digit",
            "xy" to "two characters",
            "gpu-dev" to "hyphen between parts",
            "gpu2" to "trailing digit",
            "a-b-c" to "repeated hyphens",
            "0plugin" to "leading digit",
            "ab-" to "trailing hyphen is allowed by the pattern",
            "x".repeat(32) to "maximum length"
        )
        for ((raw, label) in accepted) {
            assertTrue(PluginId.isValid(raw), "expected '$raw' ($label) to be valid")
        }
    }

    @Test
    fun `rejects the documented invalid shapes`() {
        val rejected = listOf(
            "a" to "single character",
            "1" to "single digit",
            "" to "empty input",
            "-ab" to "leading hyphen",
            "-" to "hyphen only",
            "AB" to "uppercase only",
            "aB" to "uppercase tail",
            "Ab" to "uppercase head",
            " ab" to "leading space",
            "ab " to "trailing space",
            "ab cd" to "inner space",
            "a_b" to "underscore",
            "_ab" to "leading underscore",
            "a.b" to "dot",
            "ab/cd" to "path separator",
            "ab\u00e9" to "non-ascii tail",
            "юникод" to "cyrillic text"
        )
        for ((raw, label) in rejected) {
            assertFalse(PluginId.isValid(raw), "expected '$raw' ($label) to be rejected")
        }
    }

    @Test
    fun `length boundaries are two to thirty-two inclusive`() {
        assertFalse(PluginId.isValid("x".repeat(1)), "1 character must be rejected")
        assertTrue(PluginId.isValid("x".repeat(2)), "2 characters must be accepted")
        assertTrue(PluginId.isValid("x".repeat(32)), "32 characters must be accepted")
        assertFalse(PluginId.isValid("x".repeat(33)), "33 characters must be rejected")
    }

    @Test
    fun `pattern is exactly the documented expression`() {
        assertEquals("^[a-z0-9][a-z0-9-]{1,31}$", PluginId.PATTERN.pattern)
    }

    @Test
    fun `isValid agrees with the pattern on random ascii input`() {
        val random = Random(SEED)
        repeat(ITERATIONS) { index ->
            val raw = randomAscii(random)
            val valid = checkedIsValid(raw)
            assertEquals(
                PluginId.PATTERN.matches(raw),
                valid,
                "iteration $index: isValid disagreed with PATTERN for ${quote(raw)}"
            )
            if (valid) {
                assertNotNull(
                    PluginId.PATTERN.matchEntire(raw),
                    "iteration $index: accepted id ${quote(raw)} must match the whole pattern"
                )
            }
        }
    }

    /** [PluginId.isValid] must never throw, whatever the input: an exception is a contract failure. */
    private fun checkedIsValid(raw: String): Boolean {
        val outcome = runCatching { PluginId.isValid(raw) }
        assertNull(outcome.exceptionOrNull(), "isValid threw for ${quote(raw)}")
        return outcome.getOrDefault(false)
    }

    private fun randomAscii(random: Random): String {
        val length = random.nextInt(MAX_FUZZ_LENGTH + 1)
        val alphabet = if (random.nextBoolean()) VALID_ALPHABET else MIXED_ALPHABET
        val builder = StringBuilder(length)
        repeat(length) { builder.append(alphabet[random.nextInt(alphabet.size)]) }
        return builder.toString()
    }

    private fun quote(raw: String): String = "'$raw' (length ${raw.length})"

    private companion object {
        private const val SEED = 20_260_214L
        private const val ITERATIONS = 300
        private const val MAX_FUZZ_LENGTH = 40
        private val VALID_ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789-".toCharArray()
        private val MIXED_ALPHABET = "abcxyzABCXYZ0189-_./ @#!\u00e9\u0436".toCharArray()
    }
}
