/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.gpu.vulkaninfo

import java.util.Locale

/** One physical device reported by `vulkaninfo --summary`. */
data class VulkanDevice(
    val index: Int,
    val name: String,
    val vendorId: Int? = null,
    val vendorName: String? = null,
    val deviceId: Int? = null,
    val deviceType: VulkanDeviceType = VulkanDeviceType.UNKNOWN,
    val apiVersion: String? = null,
    val driverVersionRaw: String? = null,
    val driverVersionDecoded: String? = null,
    val driverInfo: String? = null
) {
    /**
     * The vendor's own driver rendering (`driverInfo`) is preferred because vulkaninfo already
     * decodes `driverVersion` for well-known vendors; the decoded raw value is the fallback.
     */
    val driverVersion: String?
        get() = driverInfo?.takeIf { it.isNotBlank() }
            ?: driverVersionDecoded?.takeIf { it.isNotBlank() }
            ?: driverVersionRaw?.takeIf { it.isNotBlank() }

    /** Best-effort vendor label; an unknown numeric id is reported instead of guessed. */
    val vendorLabel: String
        get() = vendorName
            ?: vendorId?.let { String.format(Locale.ROOT, "vendor 0x%04x", it) }
            ?: "unknown vendor"
}

/** `VkPhysicalDeviceType` with the compact labels used in the console summary. */
enum class VulkanDeviceType(val label: String) {
    DISCRETE("discrete"),
    INTEGRATED("integrated"),
    VIRTUAL("virtual"),
    CPU("cpu"),
    OTHER("other"),
    UNKNOWN("unknown");

    companion object {
        fun fromRaw(raw: String?): VulkanDeviceType {
            val normalized = raw?.trim()?.uppercase(Locale.ROOT) ?: return UNKNOWN
            val short = normalized.removePrefix("VK_").removePrefix("PHYSICAL_DEVICE_TYPE_")
            return when (short) {
                "DISCRETE_GPU", "DISCRETE" -> DISCRETE
                "INTEGRATED_GPU", "INTEGRATED" -> INTEGRATED
                "VIRTUAL_GPU", "VIRTUAL" -> VIRTUAL
                "CPU" -> CPU
                "OTHER" -> OTHER
                else -> UNKNOWN
            }
        }
    }
}

/** Instance-wide information printed above the `Devices:` section. */
data class VulkanInstance(
    val apiVersion: String? = null,
    val layers: List<String> = emptyList()
) {
    /** Major.minor only, suitable for a compact section headline. */
    val majorMinor: String?
        get() = apiVersion?.split('.')?.take(2)?.takeIf { it.size == 2 }?.joinToString(".")

    val hasValidationLayer: Boolean
        get() = layers.contains(VALIDATION_LAYER)

    companion object {
        const val VALIDATION_LAYER = "VK_LAYER_KHRONOS_validation"
    }
}

/** Everything the summary renderer needs from one `vulkaninfo --summary` run. */
data class VulkanInfo(
    val instance: VulkanInstance = VulkanInstance(),
    val devices: List<VulkanDevice> = emptyList()
)

/** Why a `vulkaninfo` run could not produce device information. */
enum class VulkanFailureKind {
    VULKANINFO_MISSING,
    NO_DRIVER,
    INCOMPATIBLE_DRIVER,
    CANNOT_CREATE_INSTANCE,
    EMPTY_OUTPUT,
    TIMEOUT,
    UNKNOWN
}

/** [detail] is the single most relevant line reported by vulkaninfo, never a stack trace. */
data class VulkanFailure(val kind: VulkanFailureKind, val detail: String? = null)

/** Outcome of classifying one vulkaninfo invocation. */
sealed interface VulkanProbeResult {
    data class Success(val info: VulkanInfo) : VulkanProbeResult
    data class Failure(val failure: VulkanFailure) : VulkanProbeResult
}
