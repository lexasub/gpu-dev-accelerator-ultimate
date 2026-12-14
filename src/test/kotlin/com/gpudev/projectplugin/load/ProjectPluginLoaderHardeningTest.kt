/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.load

import com.gpudev.projectplugin.settings.ProjectPluginSettings
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ProjectPluginLoaderHardeningTest {

    @Test
    fun `status returns null for a malformed persisted plugin directory`() {
        val loader = ProjectPluginLoader()
        val malformed = "bad\u0000path"

        val status = assertDoesNotThrow<PluginStatus?>(
            { loader.status(malformed) },
            "status must not throw for a malformed path"
        )

        assertNull(status)
    }

    @Test
    fun `reload returns null when persisted plugin directory is malformed`() {
        val loader = ProjectPluginLoader()
        val state = ProjectPluginSettings.State(pluginDir = "bad\u0000path")

        val reloaded = assertDoesNotThrow<PluginStatus?>(
            { loader.reload(state) },
            "reload must not throw for a malformed path"
        )

        assertNull(reloaded)
    }
}
