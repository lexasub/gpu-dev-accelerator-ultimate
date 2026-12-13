/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.vulkan.validation

import com.gpudev.hostkit.remote.EnvironmentVariables
import java.io.File

/**
 * Detection and environment construction for `VK_LAYER_KHRONOS_validation`.
 *
 * The layer is a normal Vulkan loader layer: the loader discovers it through its default manifest
 * directories, an explicit `VK_LAYER_PATH`, or the Vulkan SDK's `bin`/`share` tree. The plugin only
 * adds `VK_LAYER_PATH` when the loader-visible directories do not contain the manifest but a
 * configured SDK directory does, because setting it unconditionally would hide layers that the
 * loader already found. Everything here is pure; the filesystem and the remote shell are probed by
 * the service through the supplied predicates.
 */
internal object VulkanValidationLayers {

    const val LAYER_NAME = "VK_LAYER_KHRONOS_validation"
    const val MANIFEST_NAME = "VkLayer_khronos_validation.json"
    const val LAYERS_ENV = "VK_INSTANCE_LAYERS"
    const val LAYER_PATH_ENV = "VK_LAYER_PATH"
    const val ADD_LAYER_PATH_ENV = "VK_ADD_LAYER_PATH"
    const val LOADER_DEBUG_ENV = "VK_LOADER_DEBUG"
    const val LOADER_DEBUG_VALUE = "error,warn"
    /** Real Khronos validation layer setting (VK_EXT_layer_settings env var form). */
    const val REPORT_FLAGS_ENV = "VK_KHRONOS_VALIDATION_REPORT_FLAGS"
    /** Real Khronos validation layer setting (VK_EXT_layer_settings env var form). */
    const val MESSAGE_ID_FILTER_ENV = "VK_KHRONOS_VALIDATION_MESSAGE_ID_FILTER"

    /** Where the loader itself looks on a POSIX system. */
    private val POSIX_LOADER_DIRECTORIES = listOf(
        "/usr/share/vulkan/explicit_layer.d",
        "/etc/vulkan/explicit_layer.d",
        "/usr/local/share/vulkan/explicit_layer.d"
    )

    enum class State {
        /** The loader's own search finds the manifest; no `VK_LAYER_PATH` is needed. */
        FOUND,

        /** The manifest exists, but only below a path that must be passed via `VK_LAYER_PATH`. */
        NEEDS_LAYER_PATH,

        /** No manifest was found anywhere the plugin knows about. */
        MISSING,

        /** The probe could not run (ssh failure); proceed and let the loader report the truth. */
        UNKNOWN
    }

    data class Status(
        val state: State,
        val layerPath: String? = null,
        val searched: List<String> = emptyList()
    ) {
        /** True when the layer may be available; [UNKNOWN] is optimistic on purpose. */
        val usable: Boolean get() = state != State.MISSING
    }

    fun defaultLoaderDirectories(windows: Boolean, environment: Map<String, String> = emptyMap()): List<String> {
        val configured = pathEntries(environment[LAYER_PATH_ENV]) + pathEntries(environment[ADD_LAYER_PATH_ENV])
        val defaults = if (windows) emptyList() else POSIX_LOADER_DIRECTORIES
        return (configured + defaults).distinct()
    }

    /** Layer manifest directories derived from a Vulkan SDK root. */
    fun sdkDirectories(vulkanSdk: String, windows: Boolean): List<String> {
        val root = vulkanSdk.trim()
        if (root.isEmpty()) return emptyList()
        return if (windows) {
            listOf(subPath(root, windows, "Bin"), subPath(root, windows, "etc", "vulkan", "explicit_layer.d"))
        } else {
            listOf(
                subPath(root, windows, "share", "vulkan", "explicit_layer.d"),
                subPath(root, windows, "etc", "vulkan", "explicit_layer.d")
            )
        }.distinct()
    }

    /** `VK_LAYER_PATH`/`VK_ADD_LAYER_PATH` values from a profile's environment list. */
    fun configuredDirectories(environment: List<String>, windows: Boolean): List<String> {
        val entries = EnvironmentVariables.parse(environment)
            .filter { it.name == LAYER_PATH_ENV || it.name == ADD_LAYER_PATH_ENV }
        return entries.flatMap { pathEntries(it.value, windows) }.distinct()
    }

    /** Pure status decision over already-computed directory lists. */
    fun status(loaderDirectories: List<String>, sdkDirectories: List<String>, exists: (String) -> Boolean): Status {
        val searched = (loaderDirectories + sdkDirectories).distinct()
        loaderDirectories.firstOrNull(exists)?.let { return Status(State.FOUND, null, searched) }
        sdkDirectories.firstOrNull(exists)?.let { return Status(State.NEEDS_LAYER_PATH, it, searched) }
        return Status(State.MISSING, sdkDirectories.firstOrNull(), searched)
    }

    fun unknown(loaderDirectories: List<String>, sdkDirectories: List<String>): Status =
        Status(State.UNKNOWN, sdkDirectories.firstOrNull(), (loaderDirectories + sdkDirectories).distinct())

    /**
     * Invocation-local environment entries. Profile environment is appended by `GpuToolchain`, so
     * these values win for the same key; `VK_LAYER_PATH` is emitted only when it can actually help.
     *
     * [extraLayerPath] is an explicit profile override: when non-blank it is passed as
     * `VK_LAYER_PATH` (a real loader variable) so the user can point at a custom manifest dir.
     * [reportFlags] and [messageIdFilter] map to real Khronos validation layer settings
     * (`VK_KHRONOS_VALIDATION_REPORT_FLAGS` / `VK_KHRONOS_VALIDATION_MESSAGE_ID_FILTER`).
     */
    fun environment(
        status: Status,
        loaderDebug: Boolean,
        extraLayerPath: String = "",
        reportFlags: String = "",
        messageIdFilter: String = ""
    ): List<String> = buildList {
        fun normalizeSettingList(value: String): String? =
            value.split(Regex("[,;\\s]+"))
                .map(String::trim)
                .filter(String::isNotEmpty)
                .distinct()
                .joinToString(",")
                .ifEmpty { null }

        add("$LAYERS_ENV=$LAYER_NAME")
        val explicit = extraLayerPath.trim()
        if (explicit.isNotEmpty()) {
            add("$LAYER_PATH_ENV=$explicit")
        } else if (status.state == State.NEEDS_LAYER_PATH || status.state == State.UNKNOWN) {
            status.layerPath?.let { add("$LAYER_PATH_ENV=$it") }
        }
        if (loaderDebug) add("$LOADER_DEBUG_ENV=$LOADER_DEBUG_VALUE")
        normalizeSettingList(reportFlags)?.let { add("$REPORT_FLAGS_ENV=$it") }
        normalizeSettingList(messageIdFilter)?.let { add("$MESSAGE_ID_FILTER_ENV=$it") }
    }

    fun missingMessage(profileName: String, searched: List<String>): String {
        val shown = searched.take(6).joinToString(", ").ifBlank { "(no directories)" }
        return "Vulkan validation layer '$LAYER_NAME' was not found. Install the validation layer " +
            "package (Arch: sudo pacman -S vulkan-validation-layers; Debian/Ubuntu: " +
            "sudo apt install vulkan-validationlayers) or the Vulkan SDK. Alternatively set " +
            "$LAYER_PATH_ENV in the toolchain profile environment to the directory containing " +
            "$MANIFEST_NAME. Profile: '$profileName'. Searched: $shown."
    }

    /** One shell probe that finds the first manifest in loader-visible, then SDK-only directories. */
    fun probeScript(loaderDirectories: List<String>, sdkDirectories: List<String>): String =
        directoryProbe("loader", loaderDirectories) + "; " + directoryProbe("sdk", sdkDirectories)

    /** Parses the `loader:<dir>` / `sdk:<dir>` line produced by [probeScript]. */
    fun statusFromProbe(stdout: String, loaderDirectories: List<String>, sdkDirectories: List<String>): Status {
        val searched = (loaderDirectories + sdkDirectories).distinct()
        val line = stdout.lineSequence().map(String::trim).firstOrNull(String::isNotEmpty)
        return when {
            line == null -> Status(State.MISSING, null, searched)
            line.startsWith("loader:") -> Status(State.FOUND, null, searched)
            line.startsWith("sdk:") -> Status(State.NEEDS_LAYER_PATH, line.removePrefix("sdk:"), searched)
            else -> Status(State.MISSING, null, searched)
        }
    }

    private fun directoryProbe(prefix: String, directories: List<String>): String {
        if (directories.isEmpty()) return "true"
        val quoted = directories.joinToString(" ") { quote(it) }
        return "for d in $quoted; do [ -f \"\$d/$MANIFEST_NAME\" ] && " +
            "{ echo \"$prefix:\$d\"; exit 0; }; done"
    }

    fun pathEntries(value: String?, windows: Boolean = false): List<String> =
        value.orEmpty().split(if (windows) ';' else ':')
            .map(String::trim)
            .filter(String::isNotEmpty)

    private fun subPath(root: String, windows: Boolean, vararg parts: String): String {
        val separator = if (windows) "\\" else "/"
        return root.trimEnd('\\', '/') + separator + parts.joinToString(separator)
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    /** Convenience for the service's local check. */
    fun manifestExists(directory: String): Boolean = File(directory, MANIFEST_NAME).isFile
}
