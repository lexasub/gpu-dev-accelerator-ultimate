/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.settings

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service

/**
 * Application-level settings for GPU toolchain integration.
 * Empty paths mean "resolve from PATH".
 *
 * Schema v2 stores a list of named [ToolchainProfile]s; schema v3 adds a per-profile
 * [ToolchainProfile.buildPreset] and folds the old `-g`/`-G` toggles into it. The flat properties
 * below are the v1 schema: they are still read from old XML, and after [State.normalize] they
 * mirror the selected profile so existing call sites (`state.nvccPath`, ...) keep working unchanged.
 */
@Service(Service.Level.APP)
@State(
    name = "com.jakubjirak.gpudev.ultimate.Settings",
    storages = [Storage("com-jakubjirak-gpudev-ultimate.xml")]
)
class GpuDevSettings : PersistentStateComponent<GpuDevSettings.State> {

    data class State(
        var schemaVersion: Int = LEGACY_SCHEMA_VERSION,
        // v1 flat fields; migrated into [profiles] on load and kept in sync with the selection.
        var nvccPath: String = "",
        var gpuArch: String = "",
        var extraNvccFlags: String = "",
        var sanitizerPath: String = "",
        var ncuPath: String = "",
        var cudaGdbPath: String = "",
        var nvccDebugHost: Boolean = false,
        var nvccDebugDevice: Boolean = false,
        var toolTimeoutSeconds: Int = 300,
        var transferRemoteFiles: Boolean = false,
        var cudaGdbLastExecutable: String = "",
        var cudaGdbProgramArguments: String = "",
        var cudaGdbWorkingDirectory: String = "",
        var cudaGdbExtraArgs: String = "",
        // v2 fields.
        var profiles: MutableList<ToolchainProfile> = mutableListOf(),
        var selectedProfileId: String = ToolchainProfile.LOCAL_ID
    ) {

        /** Selected profile, or the first profile when the selection is stale. */
        fun selectedProfile(): ToolchainProfile =
            profiles.firstOrNull { it.id == selectedProfileId }
                ?: profiles.firstOrNull()
                ?: ToolchainProfile.local()

        /** Looks up a profile by id; a null id means "the selected profile". */
        fun profile(id: String?): ToolchainProfile? =
            if (id == null) {
                profiles.firstOrNull { it.id == selectedProfileId } ?: profiles.firstOrNull()
            } else {
                profiles.firstOrNull { it.id == id }
            }

        /**
         * Brings any loaded state to v2: migrates the flat v1 fields into profiles, repairs the
         * selection, and refreshes the legacy mirror fields from the selected profile.
         * Idempotent, so it is safe to call from both [loadState] and [getState].
         */
        fun normalize() {
            if (profiles.isEmpty()) migrateLegacyProfile()
            if (schemaVersion < CURRENT_SCHEMA_VERSION) migrateDebugTogglesToPreset()
            if (profiles.none { it.id == selectedProfileId }) selectedProfileId = profiles.first().id
            schemaVersion = CURRENT_SCHEMA_VERSION
            syncLegacyFields()
        }

        private fun migrateLegacyProfile() {
            profiles = mutableListOf(
                profileFromLegacy(ToolchainProfile.LOCAL_ID, "Local", ToolchainKind.LOCAL),
                profileFromLegacy(
                    ToolchainProfile.CLION_DEFAULT_ID,
                    "CLion SSH (default)",
                    ToolchainKind.CLION_SSH_DEFAULT
                )
            )
            selectedProfileId = ToolchainProfile.LOCAL_ID
        }

        /** Both v1 profiles get the old flat values so behavior is preserved for either choice. */
        private fun profileFromLegacy(id: String, name: String, kind: ToolchainKind): ToolchainProfile =
            ToolchainProfile(
                id = id,
                name = name,
                kind = kind,
                nvccPath = nvccPath,
                sanitizerPath = sanitizerPath,
                ncuPath = ncuPath,
                cudaGdbPath = cudaGdbPath,
                gpuArch = gpuArch,
                extraNvccFlags = extraNvccFlags,
                buildPreset = if (nvccDebugHost || nvccDebugDevice) {
                    NvccBuildPreset.DEBUG
                } else {
                    NvccBuildPreset.DEFAULT
                },
                toolTimeoutSeconds = toolTimeoutSeconds,
                transferRemoteFiles = transferRemoteFiles,
                mapping = ToolchainMappingSettings(mode = PathMappingMode.IDENTITY)
            )

        /**
         * v3 replaced the `-g` and `-G` checkboxes with [ToolchainProfile.buildPreset]: a profile
         * that asked for either flag keeps its debug output by moving to DEBUG, and the stale
         * booleans are cleared so only one representation survives.
         */
        private fun migrateDebugTogglesToPreset() {
            profiles.forEach { profile ->
                if (profile.nvccDebugHost || profile.nvccDebugDevice) {
                    profile.buildPreset = NvccBuildPreset.DEBUG
                }
                profile.nvccDebugHost = false
                profile.nvccDebugDevice = false
            }
        }

        private fun syncLegacyFields() {
            val profile = selectedProfile()
            nvccPath = profile.nvccPath
            gpuArch = profile.gpuArch
            extraNvccFlags = profile.extraNvccFlags
            sanitizerPath = profile.sanitizerPath
            ncuPath = profile.ncuPath
            cudaGdbPath = profile.cudaGdbPath
            nvccDebugHost = profile.nvccDebugHost
            nvccDebugDevice = profile.nvccDebugDevice
            toolTimeoutSeconds = profile.toolTimeoutSeconds
            transferRemoteFiles = profile.transferRemoteFiles
        }

        companion object {
            const val LEGACY_SCHEMA_VERSION = 1
            const val CURRENT_SCHEMA_VERSION = 3
        }
    }

    private var myState = State()

    override fun getState(): State {
        myState.normalize()
        return myState
    }

    override fun loadState(state: State) {
        state.normalize()
        myState = state
    }

    companion object {
        fun getInstance(): GpuDevSettings = service()
    }
}
