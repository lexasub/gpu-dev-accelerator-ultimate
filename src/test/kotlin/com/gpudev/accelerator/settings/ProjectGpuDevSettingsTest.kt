/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.settings

import com.intellij.util.xmlb.XmlSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ProjectGpuDevSettingsTest {

    @Test
    fun `project selection overrides the application selection`() {
        val state = ProjectGpuDevSettings.State(selectedProfileId = "5090")

        assertEquals("5090", state.effectiveProfileId("local"))
    }

    @Test
    fun `null or blank project selection falls back to the application selection`() {
        assertEquals("local", ProjectGpuDevSettings.State().effectiveProfileId("local"))
        assertEquals("local", ProjectGpuDevSettings.State(selectedProfileId = "  ").effectiveProfileId("local"))
    }

    @Test
    fun `selecting normalizes blank ids to no override`() {
        val state = ProjectGpuDevSettings.State()

        state.select("3060")
        assertEquals("3060", state.selectedProfileId)

        state.select("   ")
        assertNull(state.selectedProfileId)
    }

    @Test
    fun `records and updates the last used profile per action`() {
        val state = ProjectGpuDevSettings.State()

        state.recordUsage("memory-check", "5090")
        state.recordUsage("profile-executable", "3060")
        state.recordUsage("memory-check", "3060")

        assertEquals("3060", state.lastUsedProfileId("memory-check"))
        assertEquals("3060", state.lastUsedProfileId("profile-executable"))
        assertNull(state.lastUsedProfileId("unknown-action"))
    }

    @Test
    fun `ignores blank action ids and blank profile ids`() {
        val state = ProjectGpuDevSettings.State()

        state.recordUsage("", "5090")
        state.recordUsage("memory-check", " ")
        state.recordUsage("memory-check", null)

        assertEquals(emptyMap<String, String>(), state.lastUsedByAction)
    }

    @Test
    fun `round-trips the project state through the IntelliJ serializer`() {
        val state = ProjectGpuDevSettings.State(
            selectedProfileId = "3060",
            lastUsedByAction = mutableMapOf("memory-check" to "5090", "compile-cuda" to "3060")
        )

        val element = XmlSerializer.serialize(state)
        val restored = XmlSerializer.deserialize(element, ProjectGpuDevSettings.State::class.java)

        assertEquals("3060", restored.selectedProfileId)
        assertEquals(state.lastUsedByAction, restored.lastUsedByAction)
    }
}
