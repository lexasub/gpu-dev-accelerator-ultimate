/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

import com.gpudev.hostkit.launch.LaunchTarget
import com.gpudev.hostkit.remote.RemoteTarget
import com.gpudev.hostkit.remote.RemoteTransport
import com.gpudev.toolchain.ResolvedToolchain
import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.toolchain.settings.ToolchainPresentation
import com.gpudev.toolchain.settings.ToolchainRemoteSettings

/**
 * The transport-facing view of one profile's SSH settings.
 *
 * The transport package knows nothing about settings, so this is the single place where a
 * persisted profile becomes a [RemoteTarget]; everything else on the profile stays behind.
 */
internal fun ToolchainRemoteSettings.asRemoteTarget(): RemoteTarget = RemoteTarget(
    host = host,
    port = port,
    user = user,
    workingRoot = target,
    identityFile = identityFile,
    extraOptions = extraSshOptions,
    connectTimeoutSeconds = connectTimeoutSeconds
)

/**
 * Adapts a bare [RemoteTransport] (for example CLion's deployment API) to the provenance-aware
 * adapter. The transport itself stays free of tool resolution, which is why the bridge is needed.
 */
internal fun RemoteTransport.asToolExecutionAdapter(): ToolExecutionAdapter =
    RemoteToolExecutionAdapter(asRemoteToolTransport())

/** Same bridge as [asToolExecutionAdapter], for callers that only need the transport contract. */
internal fun RemoteTransport.asRemoteToolTransport(): RemoteToolTransport =
    object : RemoteToolTransport, RemoteTransport by this {}

/** The active CLion backend cannot host an interactive debugger console. */
internal const val CLION_INTERACTIVE_REFUSAL: String =
    "The active CLion toolchain is remote and CLion's deployment API cannot host an interactive " +
        "debugger session. Select a Local or Plugin SSH (shared filesystem) toolchain."

/**
 * Translates the active toolchain into the domain-free launch target used by the host components.
 *
 * This is the only place where a launch component learns which backend is active; everything below
 * it works with [LaunchTarget] alone.
 */
internal fun ResolvedToolchain.asLaunchTarget(): LaunchTarget = when (profile.kind) {
    ToolchainKind.LOCAL -> LaunchTarget.Local
    ToolchainKind.PLUGIN_SSH_SHARED_FS -> LaunchTarget.SharedFilesystem(
        remote = profile.remote.asRemoteTarget(),
        mapper = mapper,
        displayName = ToolchainPresentation.displayName(profile)
    )
    ToolchainKind.CLION_SSH_DEFAULT -> LaunchTarget.Unsupported(CLION_INTERACTIVE_REFUSAL)
}
