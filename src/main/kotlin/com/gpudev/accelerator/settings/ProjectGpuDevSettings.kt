/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.settings

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.project.Project

/**
 * Project-scoped toolchain selection.
 *
 * The application-level [GpuDevSettings] owns the profile definitions and the default selection.
 * A project may override that default so that, for example, one project always runs on the 5090
 * while another runs on the 3060. The override is persisted with the project, not with the IDE.
 *
 * [State.lastUsedByAction] remembers which profile each tool action last ran against. The
 * selection itself is still the single source of truth for execution; the map is a small piece of
 * history that lets UI surfaces show a sensible default per action.
 */
@Service(Service.Level.PROJECT)
@State(
    name = "GpuDevProjectSettings",
    storages = [Storage("gpu-dev-accelerator-project.xml")]
)
class ProjectGpuDevSettings : PersistentStateComponent<ProjectGpuDevSettings.State> {

    data class State(
        /** `null` means "use the application-level selection". */
        var selectedProfileId: String? = null,
        /** Action id -> profile id of the last run of that action. */
        var lastUsedByAction: MutableMap<String, String> = mutableMapOf()
    ) {

        /** Project override first, application selection second. */
        fun effectiveProfileId(appSelectedProfileId: String): String =
            selectedProfileId?.takeIf { it.isNotBlank() } ?: appSelectedProfileId

        /** An empty or blank id clears the override and falls back to the application default. */
        fun select(profileId: String?) {
            selectedProfileId = profileId?.takeIf { it.isNotBlank() }
        }

        fun recordUsage(actionId: String, profileId: String?) {
            val action = actionId.takeIf { it.isNotBlank() } ?: return
            val profile = profileId?.takeIf { it.isNotBlank() } ?: return
            lastUsedByAction[action] = profile
        }

        fun lastUsedProfileId(actionId: String): String? =
            lastUsedByAction[actionId]?.takeIf { it.isNotBlank() }
    }

    private var myState = State()

    override fun getState(): State = myState

    override fun loadState(state: State) {
        myState = state
    }

    override fun noStateLoaded() {
        myState = State()
    }

    val selectedProfileId: String?
        get() = myState.selectedProfileId

    fun effectiveProfileId(appSelectedProfileId: String): String =
        myState.effectiveProfileId(appSelectedProfileId)

    /** Selects a project override; `null` restores the application-level default. */
    fun selectProfile(profileId: String?) {
        val normalized = profileId?.takeIf { it.isNotBlank() }
        if (myState.selectedProfileId == normalized) return
        myState.select(normalized)
        GpuToolchainTopics.notifyChanged()
    }

    fun recordUsage(actionId: String, profileId: String?) {
        myState.recordUsage(actionId, profileId)
    }

    fun lastUsedProfileId(actionId: String): String? = myState.lastUsedProfileId(actionId)

    companion object {
        fun getInstance(project: Project): ProjectGpuDevSettings =
            project.getService(ProjectGpuDevSettings::class.java)
    }
}
