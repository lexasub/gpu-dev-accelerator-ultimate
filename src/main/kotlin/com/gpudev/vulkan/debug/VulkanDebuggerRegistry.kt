/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.vulkan.debug

import com.intellij.openapi.project.Project

/** One provider together with its availability on the current project. */
data class VulkanDebuggerStatus(
    val provider: VulkanDebuggerProvider,
    val availability: VulkanDebuggerAvailability
)

/** What the registry picked for a capture/open request. */
sealed interface VulkanDebuggerSelection {
    data class Ready(val status: VulkanDebuggerStatus) : VulkanDebuggerSelection

    data class Unavailable(
        val message: String,
        val statuses: List<VulkanDebuggerStatus>
    ) : VulkanDebuggerSelection
}

/**
 * Provider discovery and selection for the Vulkan graphics debugger extension point.
 *
 * Selection is deliberately separate from discovery: [select] and [degradationMessage] take plain
 * status lists, so provider order, availability and the no-provider message are unit-testable
 * without an IDE or a real vendor tool.
 */
object VulkanDebuggerRegistry {

    /** Registered providers; empty when the extension point is not registered (never throws). */
    fun providers(): List<VulkanDebuggerProvider> =
        runCatching { VulkanDebuggerProvider.EP_NAME.extensionList }.getOrElse { emptyList() }

    /** Resolve availability once per provider, turning a broken provider into an unavailable one. */
    fun evaluate(
        project: Project,
        providers: List<VulkanDebuggerProvider> = providers()
    ): List<VulkanDebuggerStatus> = providers.map { provider ->
        VulkanDebuggerStatus(provider, availabilityOf(provider, project))
    }

    fun available(statuses: List<VulkanDebuggerStatus>): List<VulkanDebuggerStatus> =
        statuses.filter { it.availability.available }

    /** First available provider in registration order. */
    fun select(statuses: List<VulkanDebuggerStatus>): VulkanDebuggerSelection =
        available(statuses).firstOrNull()
            ?.let(VulkanDebuggerSelection::Ready)
            ?: VulkanDebuggerSelection.Unavailable(degradationMessage(statuses), statuses)

    fun select(project: Project): VulkanDebuggerSelection = select(evaluate(project))

    /**
     * User-facing explanation used instead of an exception or a silent no-op: it names every
     * provider that was considered, repeats its reason, and says what to install.
     */
    fun degradationMessage(statuses: List<VulkanDebuggerStatus>): String = buildString {
        append("No Vulkan graphics debugger is available.")
        if (statuses.isEmpty()) {
            append(" This IDE build has no Vulkan debugger provider installed.")
        } else {
            statuses.forEach { status ->
                append("\n- ").append(status.provider.displayName).append(": ")
                append(status.availability.reason ?: "not available")
            }
        }
        append("\nInstall RenderDoc (renderdoccmd) and retry. AMD RGP support is not implemented yet.")
    }

    private fun availabilityOf(provider: VulkanDebuggerProvider, project: Project): VulkanDebuggerAvailability =
        runCatching { provider.availability(project) }.getOrElse { cause ->
            VulkanDebuggerAvailability.unavailable(
                "availability check failed (${cause.message ?: cause.javaClass.simpleName})"
            )
        }
}
