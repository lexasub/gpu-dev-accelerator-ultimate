/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.gpu.vulkaninfo

import java.util.Locale

/**
 * Vendor names and version decoding for the values printed by `vulkaninfo --summary`.
 *
 * `vulkaninfo` normally prints already-decoded dotted versions, so decoding only happens when a
 * raw packed number is present (for example a loader that could not query
 * `VK_KHR_driver_properties`). Every number is formatted with [Locale.ROOT] so a comma-decimal
 * locale cannot change the output.
 */
object VulkanVendor {

    const val NVIDIA = 0x10DE
    const val AMD = 0x1002
    const val INTEL = 0x8086
    const val APPLE = 0x106B
    const val ARM = 0x13B5
    const val QUALCOMM = 0x5143
    const val MESA = 0x10005

    private const val MAJOR_SHIFT = 22
    private const val MINOR_SHIFT = 12
    private const val MINOR_MASK = 0x3FF
    private const val PATCH_MASK = 0xFFF
    private const val NVIDIA_MINOR_SHIFT = 14
    private const val NVIDIA_MINOR_MASK = 0xFF
    private const val NVIDIA_PATCH_SHIFT = 6
    private const val NVIDIA_BUILD_MASK = 0x3F

    /** Best-effort PCI vendor name; `null` when the id is not one of the well-known vendors. */
    fun name(vendorId: Int?): String? = when (vendorId) {
        NVIDIA -> "NVIDIA"
        AMD -> "AMD"
        INTEL -> "Intel"
        APPLE -> "Apple"
        ARM -> "ARM"
        QUALCOMM -> "Qualcomm"
        MESA -> "Mesa"
        else -> null
    }

    /** Parses `0x10de`-style hexadecimal ids and plain decimal ids; anything else is unknown. */
    fun parseId(raw: String?): Int? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val hex = value.removePrefix("0x").removePrefix("0X")
        return if (hex.length != value.length) hex.toIntOrNull(16) else value.toIntOrNull()
    }

    /** `VK_MAKE_VERSION`-style API version: `1.4.312` in, `1.4.312` out. */
    fun decodeApiVersion(raw: String?): String? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (value.contains('.')) return value
        val packed = packedValue(value) ?: return value
        val major = (packed ushr MAJOR_SHIFT) and MINOR_MASK.toLong()
        val minor = (packed ushr MINOR_SHIFT) and MINOR_MASK.toLong()
        val patch = packed and PATCH_MASK.toLong()
        return String.format(Locale.ROOT, "%d.%d.%d", major, minor, patch)
    }

    /**
     * Decodes a packed `driverVersion` when vulkaninfo printed a bare number.
     *
     * NVIDIA packs `major.minor.patch.build` into 10/8/8/6 bits; every other vendor follows the
     * generic Vulkan 10/10/12 layout. A dotted value is already decoded and is returned untouched.
     */
    fun decodeDriverVersion(raw: String?, vendorId: Int?): String? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (value.contains('.')) return value
        val packed = packedValue(value) ?: return value
        if (vendorId != NVIDIA) return decodeApiVersion(value)
        val major = (packed ushr MAJOR_SHIFT) and MINOR_MASK.toLong()
        val minor = (packed ushr NVIDIA_MINOR_SHIFT) and NVIDIA_MINOR_MASK.toLong()
        val patch = (packed ushr NVIDIA_PATCH_SHIFT) and NVIDIA_MINOR_MASK.toLong()
        val build = packed and NVIDIA_BUILD_MASK.toLong()
        return String.format(Locale.ROOT, "%d.%d.%d.%d", major, minor, patch, build)
    }

    private fun packedValue(raw: String): Long? {
        val hex = raw.removePrefix("0x").removePrefix("0X")
        return if (hex.length != raw.length) hex.toLongOrNull(16) else raw.toLongOrNull()
    }
}
