/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.gpu.vulkaninfo

/**
 * Renders parsed Vulkan information as compact console text.
 *
 * The output is stable: devices are ordered by their reported index, and every line uses plain
 * string interpolation (integers render identically under every locale).
 */
object VulkanInfoSummary {

    fun format(info: VulkanInfo): String {
        val headline = headline(info.instance)
        val devices = info.devices.sortedBy { it.index }
        val body = if (devices.isEmpty()) {
            listOf("$headline: no physical devices reported")
        } else {
            val noun = if (devices.size == 1) "device" else "devices"
            devices.mapIndexed { position, device ->
                val entry = describe(device)
                if (position == 0) "$headline: ${devices.size} $noun — $entry" else "  $entry"
            }
        }
        return (body + validationLine(info.instance)).joinToString("\n")
    }

    /** Actionable, stack-trace-free explanation for a failed probe. */
    fun failureMessage(failure: VulkanFailure): String = when (failure.kind) {
        VulkanFailureKind.VULKANINFO_MISSING ->
            "Vulkan: vulkaninfo not found (install vulkan-tools) — no Vulkan device information available"
        VulkanFailureKind.NO_DRIVER ->
            "Vulkan: no driver found (install an ICD: mesa-vulkan-drivers / nvidia-utils)" + said(failure.detail)
        VulkanFailureKind.INCOMPATIBLE_DRIVER ->
            "Vulkan: driver is incompatible with the installed Vulkan loader (ERROR_INCOMPATIBLE_DRIVER)" +
                said(failure.detail)
        VulkanFailureKind.CANNOT_CREATE_INSTANCE ->
            "Vulkan: cannot create a Vulkan instance (no ICD registered?)" + said(failure.detail)
        VulkanFailureKind.EMPTY_OUTPUT ->
            "Vulkan: vulkaninfo returned no output (no Vulkan driver?)"
        VulkanFailureKind.TIMEOUT ->
            "Vulkan: vulkaninfo did not finish in time"
        VulkanFailureKind.UNKNOWN ->
            "Vulkan: vulkaninfo failed" + said(failure.detail)
    }

    private fun headline(instance: VulkanInstance): String =
        instance.majorMinor?.let { "Vulkan $it" } ?: "Vulkan"

    private fun describe(device: VulkanDevice): String {
        val driver = device.driverVersion?.let { "driver $it" } ?: "driver unknown"
        val api = device.apiVersion?.let { "Vulkan $it" } ?: "Vulkan unknown"
        return "#${device.index} ${device.name} (${device.deviceType.label}, $driver, $api)"
    }

    private fun validationLine(instance: VulkanInstance): String =
        if (instance.hasValidationLayer) {
            "Validation: ${VulkanInstance.VALIDATION_LAYER} available"
        } else {
            "Validation: ${VulkanInstance.VALIDATION_LAYER} not available"
        }

    private fun said(detail: String?): String =
        detail?.takeIf { it.isNotBlank() }?.let { " — vulkaninfo said: $it" }.orEmpty()
}
