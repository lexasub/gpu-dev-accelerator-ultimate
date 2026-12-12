/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.settings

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
    /** Which GPU tool family this profile describes; old XML without it loads as [ToolchainFlavor.CUDA]. */
    var flavor: ToolchainFlavor = ToolchainFlavor.CUDA,
    var nvccPath: String = "",
    var sanitizerPath: String = "",
    var ncuPath: String = "",
    var nsysPath: String = "",
    var nvdisasmPath: String = "",
    var nvidiaSmiPath: String = "",
    var cudaGdbPath: String = "",
    /**
     * CUDA Toolkit root such as `/usr/local/cuda-12.4` (or `C:\...\CUDA\v12.4`).
     *
     * When set, a blank per-tool path is derived as `<root>/bin/<tool>` on the target backend.
     * Explicit per-tool paths always win, and an empty root keeps the previous behaviour exactly.
     */
    var cudaRoot: String = "",
    /**
     * Vulkan SDK root such as `/opt/vulkan-sdk/1.4.321.0` (or `C:\VulkanSDK\1.4.321.0`).
     *
     * When set, a blank per-tool Vulkan path is derived as `<root>/bin/<tool>` (Windows `\Bin`).
     * Explicit paths always win, and an empty root keeps PATH and the known locations as fallback.
     */
    var vulkanSdk: String = "",
    var glslcPath: String = "",
    var glslangValidatorPath: String = "",
    var spirvDisPath: String = "",
    var spirvValPath: String = "",
    var vulkanInfoPath: String = "",
    var renderdocPath: String = "",
    /**
     * Extra directory containing `VkLayer_khronos_validation.json` (or a path-list on the target OS).
     * When set it is searched before the Vulkan SDK and passed as `VK_LAYER_PATH` for validation runs.
     * Empty preserves the previous loader/SDK discovery behaviour.
     */
    var vulkanValidationLayerPath: String = "",
    /**
     * Khronos validation layer `report_flags` (severity), e.g. `error,warn,perf`.
     * Empty leaves the layer default (error,warn).
     */
    var vulkanValidationReportFlags: String = "",
    /**
     * Khronos validation layer message/VUID filter (`message_id_filter`), comma- or space-separated.
     * Empty means no filter.
     */
    var vulkanValidationMessageIdFilter: String = "",
    /**
     * Ordered `KEY=value` entries applied to local tool processes and to plugin SSH commands.
     * Kept as plain strings so IntelliJ's flat XML serializer can round-trip the list.
     */
    var environment: MutableList<String> = mutableListOf(),
    var gpuArch: String = "",
    var extraNvccFlags: String = "",
    /** Named nvcc flag preset for this profile; see [NvccBuildPreset]. */
    @field:OptionTag(converter = NvccBuildPresetConverter::class)
    var buildPreset: NvccBuildPreset = NvccBuildPreset.DEFAULT,
    /**
     * Opt-in cuda-gdb startup presets, rendered as `-ex` arguments before `--args`/`-p`.
     * Booleans default to `false` so XML written before they existed loads unchanged.
     */
    var gdbBreakOnLaunch: Boolean = false,
    var gdbBreakOnError: Boolean = false,
    var gdbNoPagination: Boolean = false,
    var gdbRunOnStart: Boolean = false,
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
    fun deepCopy(): ToolchainProfile = copy(
        remote = remote.copy(),
        mapping = mapping.copy(),
        environment = environment.toMutableList()
    )

    companion object {
        const val LOCAL_ID = "local"
        const val CLION_DEFAULT_ID = "clion-ssh-default"

        fun newId(): String = "toolchain-" + UUID.randomUUID().toString().take(8)

        fun local(): ToolchainProfile =
            ToolchainProfile(id = LOCAL_ID, name = "Local", kind = ToolchainKind.LOCAL)
    }
}
