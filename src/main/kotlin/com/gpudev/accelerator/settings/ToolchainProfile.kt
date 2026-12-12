/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.settings

import com.intellij.util.xmlb.annotations.OptionTag
import java.util.UUID

/** How a [ToolchainProfile] reaches the machine that actually runs GPU tools. */
enum class ToolchainKind(val label: String) {
    LOCAL("Local machine"),
    CLION_SSH_DEFAULT("CLion SSH (default toolchain)"),
    PLUGIN_SSH_SHARED_FS("Plugin SSH (shared filesystem)")
}

/** How local paths are translated to paths seen by the tool host. */
enum class PathMappingMode(val label: String) {
    IDENTITY("Identity (same paths)"),
    PREFIX_PAIR("Prefix pair")
}

/** SSH connection settings for a remote profile. Ignored for [ToolchainKind.LOCAL]. */
data class ToolchainRemoteSettings(
    var host: String = "",
    var port: Int = 22,
    var user: String = "",
    /**
     * Remote working root for the plugin SSH backend ([ToolchainKind.PLUGIN_SSH_SHARED_FS]).
     *
     * Commands that do not set their own working directory run here; a per-command directory always
     * wins, and paths still come from the mapping settings, so this is a fallback rather than a
     * second source of paths. Empty preserves the previous behaviour (the ssh login directory).
     * CLion's default SSH toolchain ignores it because CLion owns its deployment mapping.
     */
    var target: String = "",
    var identityFile: String = "",
    var extraSshOptions: String = "",
    var connectTimeoutSeconds: Int = 10
)

/** Local-to-remote path translation settings. */
data class ToolchainMappingSettings(
    var mode: PathMappingMode = PathMappingMode.IDENTITY,
    var localRoot: String = "",
    var remoteRoot: String = "",
    var caseSensitive: Boolean = true
)

/**
 * One named toolchain configuration. All executable paths are stored per profile so that a
 * local and several remote toolchains can coexist; empty paths mean "resolve from PATH".
 *
 * The property layout mirrors the persisted XML schema. Keep it flat and default-initialized:
 * IntelliJ's state serializer needs a no-argument constructor and public mutable properties.
 */
@Suppress("LongParameterList")
data class ToolchainProfile(
    var id: String = "",
    var name: String = "",
    var kind: ToolchainKind = ToolchainKind.LOCAL,
    var nvccPath: String = "",
    var sanitizerPath: String = "",
    var ncuPath: String = "",
    var nsysPath: String = "",
    var nvdisasmPath: String = "",
    var nvidiaSmiPath: String = "",
    var cudaGdbPath: String = "",
    var gpuArch: String = "",
    var extraNvccFlags: String = "",
    /** Named nvcc flag preset for this profile; see [NvccBuildPreset]. */
    @field:OptionTag(converter = NvccBuildPresetConverter::class)
    var buildPreset: NvccBuildPreset = NvccBuildPreset.DEFAULT,
    /**
     * Legacy v2 XML only: `-g`/`-G` now come from [buildPreset] (DEBUG emits both).
     * [GpuDevSettings.State.normalize] folds these toggles into the preset and clears them.
     */
    var nvccDebugHost: Boolean = false,
    var nvccDebugDevice: Boolean = false,
    var toolTimeoutSeconds: Int = 300,
    var transferRemoteFiles: Boolean = false,
    var remote: ToolchainRemoteSettings = ToolchainRemoteSettings(),
    var mapping: ToolchainMappingSettings = ToolchainMappingSettings()
) {
    val requiresRemoteTransport: Boolean get() = kind != ToolchainKind.LOCAL

    /** Structural copy used by the settings UI so edits do not touch applied state. */
    fun deepCopy(): ToolchainProfile = copy(remote = remote.copy(), mapping = mapping.copy())

    companion object {
        const val LOCAL_ID = "local"
        const val CLION_DEFAULT_ID = "clion-ssh-default"

        fun newId(): String = "toolchain-" + UUID.randomUUID().toString().take(8)

        fun local(): ToolchainProfile =
            ToolchainProfile(id = LOCAL_ID, name = "Local", kind = ToolchainKind.LOCAL)
    }
}
