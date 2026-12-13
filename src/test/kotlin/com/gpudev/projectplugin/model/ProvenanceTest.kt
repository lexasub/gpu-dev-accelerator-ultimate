/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Pins the resolution contract: every factory tags the layer it belongs to, and presence is decided
 * by the payload alone.
 *
 * The chosen semantics of [ResolvedValue.isPresent] is `value != null`, independent of
 * [Provenance]. A non-null value tagged [Provenance.NONE] still counts as present, and a null value
 * tagged [Provenance.USER] does not. Provenance records which layer produced a value; it never
 * hides a payload that exists.
 */
class ProvenanceTest {

    @Test
    fun `user factory records the user layer and keeps the origin`() {
        val withOrigin = ResolvedValue.user("cuda-gen", "settings.json")
        assertEquals("cuda-gen", withOrigin.value)
        assertEquals(Provenance.USER, withOrigin.provenance)
        assertEquals("settings.json", withOrigin.origin)
        assertTrue(withOrigin.isPresent)

        val withoutOrigin = ResolvedValue.user("cuda-gen")
        assertEquals(Provenance.USER, withoutOrigin.provenance)
        assertNull(withoutOrigin.origin)
        assertTrue(withoutOrigin.isPresent)
    }

    @Test
    fun `plugin factory records the plugin origin`() {
        val value = ResolvedValue.plugin("ncu", "plugins/demo/plugin.json")
        assertEquals("ncu", value.value)
        assertEquals(Provenance.PLUGIN, value.provenance)
        assertEquals("plugins/demo/plugin.json", value.origin)
        assertTrue(value.isPresent)
    }

    @Test
    fun `auto factory accepts a null value`() {
        val present = ResolvedValue.auto("gpu")
        assertEquals("gpu", present.value)
        assertEquals(Provenance.AUTO, present.provenance)
        assertNull(present.origin)
        assertTrue(present.isPresent)

        val absent = ResolvedValue.auto<String>(null)
        assertNull(absent.value)
        assertEquals(Provenance.AUTO, absent.provenance)
        assertNull(absent.origin)
        assertFalse(absent.isPresent)
    }

    @Test
    fun `none factory carries no value`() {
        val none = ResolvedValue.none<String>()
        assertNull(none.value)
        assertEquals(Provenance.NONE, none.provenance)
        assertNull(none.origin)
        assertFalse(none.isPresent)
    }

    @Test
    fun `isPresent follows the value and ignores the provenance`() {
        assertTrue(ResolvedValue("payload", Provenance.NONE).isPresent)
        assertFalse(ResolvedValue<String>(null, Provenance.USER).isPresent)
        assertFalse(ResolvedValue.none<String>().isPresent)
        assertTrue(ResolvedValue.auto("value").isPresent)
    }

    @Test
    fun `works with arbitrary value types`() {
        val text: ResolvedValue<String> = ResolvedValue.plugin("--fast-math", "plugins/demo/plugin.json")
        assertEquals("--fast-math", text.value)

        val setting: ResolvedValue<Setting> = ResolvedValue.user(Setting("calls", 2), "settings.json")
        assertEquals(Setting("calls", 2), setting.value)
        assertTrue(setting.isPresent)

        val generated: ResolvedValue<Setting> = ResolvedValue.auto(null)
        assertNull(generated.value)
        assertFalse(generated.isPresent)
    }

    @Test
    fun `equality and copy follow data class rules`() {
        val original = ResolvedValue.user("cuda", "settings.json")
        val sameFields = ResolvedValue("cuda", Provenance.USER, "settings.json")
        assertEquals(original, sameFields)
        assertEquals(original.hashCode(), sameFields.hashCode())

        assertNotEquals(original, original.copy(origin = "other.json"))
        assertNotEquals(original, original.copy(provenance = Provenance.PLUGIN))
        assertNotEquals(original, original.copy(value = "metal"))

        val demoted = original.copy(provenance = Provenance.PLUGIN, origin = "plugins/demo/plugin.json")
        assertEquals("cuda", demoted.value)
        assertEquals(Provenance.PLUGIN, demoted.provenance)
        assertEquals("plugins/demo/plugin.json", demoted.origin)

        assertFalse(original.copy(value = null).isPresent)
    }

    @Test
    fun `precedence picks the highest present layer`() {
        val user = ResolvedValue.user("user-value", "settings.json")
        val plugin = ResolvedValue.plugin("plugin-value", "plugins/demo/plugin.json")
        val auto = ResolvedValue.auto("auto-value")
        val emptyUser = ResolvedValue<String>(null, Provenance.USER)
        val emptyPlugin = ResolvedValue<String>(null, Provenance.PLUGIN)
        val emptyAuto = ResolvedValue<String>(null, Provenance.AUTO)

        val cases = listOf(
            ResolutionCase(
                "user wins over plugin and auto",
                listOf(user, plugin, auto),
                "user-value",
                Provenance.USER
            ),
            ResolutionCase(
                "candidate order does not matter",
                listOf(auto, plugin, user),
                "user-value",
                Provenance.USER
            ),
            ResolutionCase(
                "plugin wins when the user layer is empty",
                listOf(emptyUser, plugin, auto),
                "plugin-value",
                Provenance.PLUGIN
            ),
            ResolutionCase("auto is the last resort", listOf(emptyUser, auto), "auto-value", Provenance.AUTO),
            ResolutionCase(
                "every layer empty resolves to none",
                listOf(emptyUser, emptyPlugin, emptyAuto),
                null,
                Provenance.NONE
            ),
            ResolutionCase("no candidates resolve to none", emptyList(), null, Provenance.NONE)
        )

        for (case in cases) {
            val resolved = resolve(case.candidates)
            assertEquals(case.expectedValue, resolved.value, case.name)
            assertEquals(case.expectedProvenance, resolved.provenance, case.name)
            assertEquals(case.expectedValue != null, resolved.isPresent, case.name)
        }

        val empty = resolve(emptyList())
        assertNull(empty.value)
        assertEquals(Provenance.NONE, empty.provenance)
        assertFalse(empty.isPresent)
    }

    /**
     * Reference implementation of the documented precedence `USER > PLUGIN > AUTO`: the first
     * present candidate of the strongest layer wins, and no present candidate means [Provenance.NONE].
     */
    private fun resolve(candidates: List<ResolvedValue<String>>): ResolvedValue<String> {
        for (layer in PRECEDENCE) {
            val hit = candidates.firstOrNull { it.provenance == layer && it.isPresent }
            if (hit != null) return hit
        }
        return ResolvedValue.none()
    }

    private data class ResolutionCase(
        val name: String,
        val candidates: List<ResolvedValue<String>>,
        val expectedValue: String?,
        val expectedProvenance: Provenance
    )

    private data class Setting(val key: String, val calls: Int)

    private companion object {
        private val PRECEDENCE = listOf(Provenance.USER, Provenance.PLUGIN, Provenance.AUTO)
    }
}
