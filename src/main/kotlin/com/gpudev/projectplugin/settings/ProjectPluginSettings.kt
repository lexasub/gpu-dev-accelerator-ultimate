/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.settings

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.project.Project
import java.nio.file.Path

/**
 * Project-scoped pointer to an external project plugin directory.
 *
 * This is intentionally separate from [com.gpudev.toolchain.settings.ProjectGpuDevSettings]: it owns
 * only the plugin attachment, uses its own storage file, and must not reuse existing state names.
 */
@Service(Service.Level.PROJECT)
@State(
    name = "GpuDevProjectPluginSettings",
    storages = [Storage("gpu-dev-project-plugin.xml")]
)
class ProjectPluginSettings : PersistentStateComponent<ProjectPluginSettings.State> {

    data class State(
        /** Absolute path to the attached plugin directory, or `null` when no plugin is attached. */
        var pluginDir: String? = null,
        /** Last transport log chosen for `{log}` commands, or `null` when none is chosen. */
        var logFile: String? = null
    )

    private var myState = State()

    override fun getState(): State = myState

    override fun loadState(state: State) {
        state.pluginDir = sanitizePath(state.pluginDir)
        state.logFile = sanitizePath(state.logFile)
        myState = state
    }

    override fun noStateLoaded() {
        myState = State()
    }

    companion object {
        fun getInstance(project: Project): ProjectPluginSettings =
            project.getService(ProjectPluginSettings::class.java)

        private fun sanitizePath(raw: String?): String? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val path = runCatching { Path.of(trimmed) }.getOrNull() ?: return null
            if (!path.isAbsolute) return null
            return runCatching { path.toAbsolutePath().normalize().toString() }.getOrNull()
        }
    }
}
