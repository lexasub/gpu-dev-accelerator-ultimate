/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.gpu.vulkaninfo

/**
 * Parser for `vulkaninfo --summary`.
 *
 * The parser is deliberately tolerant: loader warnings may precede the instance header, devices
 * may omit optional fields (driver, device id, name), and output may use either `GPU0:` (summary
 * format) or `GPU id : 0 (name)` (text format) headings. CRLF output is normalised first.
 */
object VulkanInfoParser {

    private val INSTANCE_VERSION = Regex("""Vulkan Instance Version\s*:\s*(\S+)""")
    private val DEVICE_HEADER = Regex("""^GPU\s*(\d+)\s*:?\s*$""", RegexOption.IGNORE_CASE)
    private val GPU_ID_HEADER = Regex("""^GPU\s+id\s*:\s*(\d+)""", RegexOption.IGNORE_CASE)
    private val FIELD = Regex("""^([A-Za-z][A-Za-z0-9_]*)\s*=\s*(.*)$""")
    private val LAYER_NAME = Regex("""^VK_LAYER_[A-Za-z0-9_]+""")

    private val MISSING_EXECUTABLE_MARKERS = listOf(
        "cannot run program",
        "command not found",
        "not recognized as an internal or external command",
        "cannot find the file specified",
        "executable file not found"
    )
    private val MISSING_EXECUTABLE_NAMED =
        Regex("""(?i)\bvulkaninfo\b[^\n]*\b(not found|no such file or directory)\b""")
    private val DIAGNOSTIC_WORDS = listOf("error", "cannot", "failed", "not found", "warning")

    /** Markers in priority order; the first match decides the actionable failure message. */
    private val KNOWN_FAILURES = listOf(
        "Found no drivers" to VulkanFailureKind.NO_DRIVER,
        "ERROR_INCOMPATIBLE_DRIVER" to VulkanFailureKind.INCOMPATIBLE_DRIVER,
        "Cannot create Vulkan instance" to VulkanFailureKind.CANNOT_CREATE_INSTANCE,
        "Failed to detect any valid GPUs" to VulkanFailureKind.NO_DRIVER,
        "ERROR_INITIALIZATION_FAILED" to VulkanFailureKind.NO_DRIVER
    )

    /** Parses the device and instance information out of one summary output. */
    fun parse(text: String): VulkanInfo {
        val normalized = normalize(text)
        val lines = normalized.lines()
        return VulkanInfo(
            instance = VulkanInstance(
                apiVersion = INSTANCE_VERSION.find(normalized)?.groupValues?.get(1),
                layers = parseLayers(lines)
            ),
            devices = parseDevices(lines)
        )
    }

    /**
     * Classifies a finished invocation. Devices found in the output win over a non-zero exit code,
     * but explicit loader errors such as `Found no drivers!` always win over an empty device list.
     */
    fun parseResult(
        exitCode: Int,
        stdout: String,
        stderr: String,
        timedOut: Boolean = false
    ): VulkanProbeResult {
        val text = normalize(stdout + "\n" + stderr)
        val info = parse(text)
        return when {
            timedOut -> failure(VulkanFailureKind.TIMEOUT, null)
            isMissingExecutable(text, exitCode) -> failure(VulkanFailureKind.VULKANINFO_MISSING, firstDiagnosticLine(text))
            else -> parseKnownOrDevices(text, exitCode, info)
        }
    }

    /** Normalises CRLF and lone carriage returns before any line-based parsing. */
    fun normalize(text: String): String = text.replace("\r\n", "\n").replace('\r', '\n')

    private fun parseKnownOrDevices(text: String, exitCode: Int, info: VulkanInfo): VulkanProbeResult {
        val known = knownFailure(text)
        return when {
            known != null -> VulkanProbeResult.Failure(known)
            info.devices.isNotEmpty() -> VulkanProbeResult.Success(info)
            text.isBlank() -> failure(VulkanFailureKind.EMPTY_OUTPUT, null)
            exitCode == 0 -> VulkanProbeResult.Success(info)
            else -> failure(VulkanFailureKind.UNKNOWN, firstDiagnosticLine(text))
        }
    }

    private fun failure(kind: VulkanFailureKind, detail: String?): VulkanProbeResult =
        VulkanProbeResult.Failure(VulkanFailure(kind, detail))

    private fun isMissingExecutable(text: String, exitCode: Int): Boolean {
        if (MISSING_EXECUTABLE_MARKERS.any { text.contains(it, ignoreCase = true) }) return true
        if (MISSING_EXECUTABLE_NAMED.containsMatchIn(text)) return true
        return exitCode == 127 && text.contains("not found", ignoreCase = true)
    }

    private fun knownFailure(text: String): VulkanFailure? {
        val marker = KNOWN_FAILURES.firstOrNull { (needle, _) -> text.contains(needle, ignoreCase = true) }
            ?: return null
        return VulkanFailure(marker.second, lineContaining(text, marker.first))
    }

    private fun parseLayers(lines: List<String>): List<String> {
        val headerIndex = lines.indexOfFirst { isInstanceLayersHeader(it.trim()) }
        val section = if (headerIndex >= 0) {
            lines.drop(headerIndex + 1)
                .map { it.trim() }
                .takeWhile { it.isNotEmpty() }
                .mapNotNull { LAYER_NAME.find(it)?.value }
        } else {
            emptyList()
        }
        if (section.isNotEmpty()) return section.distinct()
        // Some builds omit the section header but still list layer names; scan defensively.
        return lines.asSequence()
            .map { it.trim() }
            .mapNotNull { LAYER_NAME.find(it)?.value }
            .distinct()
            .toList()
    }

    private fun isInstanceLayersHeader(line: String): Boolean =
        line.startsWith("Instance Layers", ignoreCase = true) && line.contains(':')

    private fun parseDevices(lines: List<String>): List<VulkanDevice> {
        val devices = mutableListOf<VulkanDevice>()
        var currentIndex: Int? = null
        var fields = linkedMapOf<String, String>()
        for (line in lines) {
            val trimmed = line.trim()
            val index = deviceIndex(trimmed)
            if (index != null) {
                currentIndex?.let { devices += toDevice(it, fields) }
                currentIndex = index
                fields = linkedMapOf()
            } else if (currentIndex != null) {
                val field = FIELD.matchEntire(trimmed)
                if (field != null) {
                    fields[field.groupValues[1]] = field.groupValues[2].trim()
                }
            }
        }
        currentIndex?.let { devices += toDevice(it, fields) }
        return devices.sortedBy { it.index }
    }

    private fun deviceIndex(line: String): Int? =
        DEVICE_HEADER.matchEntire(line)?.groupValues?.get(1)?.toIntOrNull()
            ?: GPU_ID_HEADER.find(line)?.groupValues?.get(1)?.toIntOrNull()

    private fun toDevice(index: Int, fields: Map<String, String>): VulkanDevice {
        val vendorId = VulkanVendor.parseId(fields["vendorID"])
        val rawDriver = fields["driverVersion"]
        return VulkanDevice(
            index = index,
            name = fields["deviceName"]?.takeIf { it.isNotBlank() } ?: "GPU $index",
            vendorId = vendorId,
            vendorName = VulkanVendor.name(vendorId),
            deviceId = VulkanVendor.parseId(fields["deviceID"]),
            deviceType = VulkanDeviceType.fromRaw(fields["deviceType"]),
            apiVersion = VulkanVendor.decodeApiVersion(fields["apiVersion"]),
            driverVersionRaw = rawDriver,
            driverVersionDecoded = VulkanVendor.decodeDriverVersion(rawDriver, vendorId),
            driverInfo = fields["driverInfo"]
        )
    }

    private fun lineContaining(text: String, marker: String): String? =
        text.lineSequence().map { it.trim() }.firstOrNull { it.contains(marker, ignoreCase = true) }

    private fun firstDiagnosticLine(text: String): String? {
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.isEmpty()) return null
        return lines.firstOrNull { line -> DIAGNOSTIC_WORDS.any { line.contains(it, ignoreCase = true) } }
            ?: lines.first()
    }
}
