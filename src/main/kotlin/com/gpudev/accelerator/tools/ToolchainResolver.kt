/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.tools

import com.gpudev.accelerator.settings.GpuDevSettings
import com.gpudev.accelerator.settings.PathMappingMode
import com.gpudev.accelerator.settings.ToolchainKind
import com.gpudev.accelerator.settings.ToolchainProfile
import com.intellij.openapi.project.Project

/**
 * A profile paired with the concrete path translation it implies.
 *
 * This is the seam for the plugin-managed SSH transport: [RemoteToolExecutionAdapter] gets its
 * paths from [mapper] through [PluginSshSharedFsTransport], while CLion keeps using its own
 * deployment mapper inside [ClionRemoteToolchain].
 */
internal data class ResolvedToolchain(
    val profile: ToolchainProfile,
    val mapper: PathMapper
) {
    val usesSharedFilesystem: Boolean get() = mapper.isSharedFs()

    /**
     * Whether the plugin should upload inputs/download outputs itself.
     *
     * CLion owns transfers for its default SSH toolchain, so there the user's opt-in flag is
     * authoritative. Shared filesystems never need plugin-managed copies.
     */
    val transferRequired: Boolean
        get() = when (profile.kind) {
            ToolchainKind.LOCAL -> false
            ToolchainKind.CLION_SSH_DEFAULT -> profile.transferRemoteFiles
            ToolchainKind.PLUGIN_SSH_SHARED_FS -> profile.transferRemoteFiles && !mapper.isSharedFs()
        }
}

/** Resolves a settings profile into the path mapping used by the execution layer. */
internal object ToolchainResolver {

    fun resolve(project: Project, profileId: String? = null): ResolvedToolchain =
        resolve(GpuDevSettings.getInstance().state, project, profileId)

    fun resolve(state: GpuDevSettings.State, project: Project, profileId: String? = null): ResolvedToolchain {
        val profile = state.profile(profileId) ?: state.selectedProfile()
        return ResolvedToolchain(profile, mapperFor(profile, project.basePath))
    }

    /** Stable cache key: any profile or mapping change produces a new adapter. */
    fun cacheKey(resolved: ResolvedToolchain): String =
        "${resolved.profile}|${resolved.mapper.javaClass.name}|${resolved.usesSharedFilesystem}"

    /**
     * Pure mapping decision, kept separate from [resolve] so it can be tested without a project.
     * A prefix mapping without both roots falls back to identity: same paths, no transfers.
     */
    fun mapperFor(profile: ToolchainProfile, localRootFallback: String? = null): PathMapper {
        val mapping = profile.mapping
        if (!profile.requiresRemoteTransport || mapping.mode != PathMappingMode.PREFIX_PAIR) {
            return IdentityPathMapper()
        }
        val localRoot = mapping.localRoot.ifBlank { localRootFallback.orEmpty() }
        if (localRoot.isBlank() || mapping.remoteRoot.isBlank()) return IdentityPathMapper()
        return PrefixPathMapper(localRoot, mapping.remoteRoot, mapping.caseSensitive)
    }
}
