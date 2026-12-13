/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain

import com.gpudev.toolchain.settings.GpuDevSettings
import com.gpudev.toolchain.settings.PathMappingMode
import com.gpudev.toolchain.settings.ProjectGpuDevSettings
import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.toolchain.settings.ToolchainProfile
import com.intellij.openapi.project.Project
import com.gpudev.hostkit.remote.IdentityPathMapper
import com.gpudev.hostkit.remote.PathMapper
import com.gpudev.hostkit.remote.PrefixPathMapper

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
        resolve(GpuDevSettings.getInstance().state, projectProfileId(project), project, profileId)

    fun resolve(state: GpuDevSettings.State, project: Project, profileId: String? = null): ResolvedToolchain =
        resolve(state, projectProfileId(project), project, profileId)

    fun resolve(
        state: GpuDevSettings.State,
        projectProfileId: String?,
        project: Project?,
        explicitProfileId: String? = null
    ): ResolvedToolchain {
        val profile = selectProfile(state, projectProfileId, explicitProfileId)
        return ResolvedToolchain(profile, mapperFor(profile, project?.basePath))
    }

    /**
     * Precedence: explicit per-run override, then the project selection, then the application
     * selection, then the first configured profile. Stale ids fall through instead of failing,
     * so removing a profile in Settings never breaks an existing project.
     */
    fun selectProfile(
        state: GpuDevSettings.State,
        projectProfileId: String?,
        explicitProfileId: String? = null
    ): ToolchainProfile {
        val candidates = listOfNotNull(
            explicitProfileId?.takeIf { it.isNotBlank() },
            projectProfileId?.takeIf { it.isNotBlank() },
            state.selectedProfileId.takeIf { it.isNotBlank() }
        )
        for (candidate in candidates) {
            state.profiles.firstOrNull { it.id == candidate }?.let { return it }
        }
        return state.profiles.firstOrNull() ?: ToolchainProfile.local()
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

    /**
     * Project services are unavailable in a few lightweight contexts (unit tests, disposed
     * projects). A missing service simply means "no project override".
     */
    private fun projectProfileId(project: Project): String? =
        runCatching { ProjectGpuDevSettings.getInstance(project).selectedProfileId }.getOrNull()
}
