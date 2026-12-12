/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.settings

/**
 * Human-readable rendering of a [ToolchainProfile], shared by the console header and the status
 * bar widget so both name the active host the same way.
 */
object ToolchainPresentation {

    fun displayName(profile: ToolchainProfile): String =
        profile.name.ifBlank { profile.id.ifBlank { "Unnamed toolchain" } }

    fun kindShort(kind: ToolchainKind): String = when (kind) {
        ToolchainKind.LOCAL -> "Local"
        ToolchainKind.CLION_SSH_DEFAULT -> "CLion SSH"
        ToolchainKind.PLUGIN_SSH_SHARED_FS -> "Plugin SSH"
    }

    fun archLabel(profile: ToolchainProfile): String =
        profile.gpuArch.ifBlank { "nvcc default" }

    /** Compact status bar text: profile, architecture, backend. */
    fun statusText(profile: ToolchainProfile): String =
        "${displayName(profile)} · ${archLabel(profile)} · ${kindShort(profile.kind)}"

    /** Console banner, e.g. `[profile: 5090 · PLUGIN_SSH_SHARED_FS · sm_120 · host: gpu.example]`. */
    fun consoleBanner(profile: ToolchainProfile): String = buildString {
        append("[profile: ")
        append(displayName(profile))
        append(" · ")
        append(profile.kind.name)
        append(" · ")
        append(archLabel(profile))
        if (profile.kind != ToolchainKind.LOCAL && profile.remote.host.isNotBlank()) {
            append(" · host: ")
            append(profile.remote.host)
        }
        append(']')
    }

    fun tooltip(profile: ToolchainProfile): String = buildString {
        append(displayName(profile))
        append(" (")
        append(profile.kind.label)
        append("), -arch ")
        append(archLabel(profile))
        if (profile.kind != ToolchainKind.LOCAL && profile.remote.host.isNotBlank()) {
            append(", host ")
            append(profile.remote.host)
        }
    }
}
