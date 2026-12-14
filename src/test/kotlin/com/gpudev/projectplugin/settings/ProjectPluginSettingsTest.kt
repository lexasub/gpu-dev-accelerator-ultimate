/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class ProjectPluginSettingsTest {

    @Test
    fun `defaults have no plugin directory or log file`() {
        val state = ProjectPluginSettings.State()

        assertNull(state.pluginDir)
        assertNull(state.logFile)
    }

    @Test
    fun `loadState preserves loaded values`() {
        val settings = ProjectPluginSettings()
        val loaded = ProjectPluginSettings.State(
            pluginDir = "/home/user/plugins/demo",
            logFile = "/home/user/plugins/demo/transport.log"
        )

        settings.loadState(loaded)

        assertEquals("/home/user/plugins/demo", settings.state.pluginDir)
        assertEquals("/home/user/plugins/demo/transport.log", settings.state.logFile)
    }

    @Test
    fun `loadState clears blank and whitespace-only paths`() {
        val settings = ProjectPluginSettings()

        settings.loadState(
            ProjectPluginSettings.State(
                pluginDir = "",
                logFile = "   "
            )
        )

        assertNull(settings.state.pluginDir)
        assertNull(settings.state.logFile)
    }

    @Test
    fun `loadState clears relative paths`() {
        val settings = ProjectPluginSettings()

        settings.loadState(
            ProjectPluginSettings.State(
                pluginDir = "plugins/demo",
                logFile = "./transport.log"
            )
        )

        assertNull(settings.state.pluginDir)
        assertNull(settings.state.logFile)
    }

    @Test
    fun `loadState normalizes valid absolute paths`() {
        val settings = ProjectPluginSettings()

        settings.loadState(
            ProjectPluginSettings.State(
                pluginDir = " /plugins/./demo/../demo ",
                logFile = "/plugins//demo/transport.log"
            )
        )

        assertEquals("/plugins/demo", settings.state.pluginDir)
        assertEquals("/plugins/demo/transport.log", settings.state.logFile)
    }

    @Test
    fun `loadState clears paths with invalid characters`() {
        val settings = ProjectPluginSettings()

        settings.loadState(
            ProjectPluginSettings.State(
                pluginDir = "/plugins/\u0000bad",
                logFile = "/plugins/transport\u0000.log"
            )
        )

        assertNull(settings.state.pluginDir)
        assertNull(settings.state.logFile)
    }

    @Test
    fun `getState returns the loaded state instance`() {
        val settings = ProjectPluginSettings()
        val loaded = ProjectPluginSettings.State(pluginDir = "/plugins/demo")

        settings.loadState(loaded)

        assertSame(loaded, settings.state)
    }

    @Test
    fun `noStateLoaded resets the state to defaults`() {
        val settings = ProjectPluginSettings()
        settings.loadState(
            ProjectPluginSettings.State(
                pluginDir = "/plugins/demo",
                logFile = "/plugins/demo/transport.log"
            )
        )

        settings.noStateLoaded()

        val state = settings.state
        assertNull(state.pluginDir)
        assertNull(state.logFile)
    }
}
