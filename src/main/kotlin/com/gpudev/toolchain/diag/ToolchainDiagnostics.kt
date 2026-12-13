/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.diag

import com.gpudev.gpu.analysis.OccupancyCalculator
import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.toolchain.settings.ToolchainFlavor
import com.gpudev.toolchain.settings.ToolchainPresentation
import com.gpudev.toolchain.settings.ToolchainProfile
import com.gpudev.hostkit.remote.EnvironmentVariables
import com.gpudev.hostkit.remote.ToolResult
import com.gpudev.toolchain.nvcc.CudaToolkitPaths
import com.gpudev.toolchain.nvcc.ToolSource
import com.gpudev.toolchain.vulkan.VulkanToolkitPaths

/** One GPU as reported by `nvidia-smi --query-gpu=...`; fields are `null` when the driver omits them. */
internal data class GpuDevice(
    val name: String,
    val driverVersion: String?,
    val computeCapability: String?,
    val memory: String?
)

/**
 * Result of probing one tool. [version] is the short version string extracted from the probe
 * output; [failure] is a one-line reason for a missing/broken tool. The rendered line is the
 * `OK|FAIL name — detail` shape used by the diagnostics console report.
 */
internal data class ToolProbe(
    val name: String,
    val required: Boolean,
    val executable: String?,
    val version: String?,
    val failure: String?,
    val timeoutSeconds: Int = ToolchainDiagnostics.PROBE_TIMEOUT_SECONDS,
    /** Resolution stage that found [executable]; `null` for hand-built probes and misses. */
    val source: ToolSource? = null
) {
    val ok: Boolean get() = version != null

    fun line(): String {
        val status = if (ok) "OK  " else "FAIL"
        val detail = version ?: failure.orEmpty()
        val origin = executable?.takeIf { source != null }?.let { " (from $it)" }.orEmpty()
        return "$status ${name.padEnd(NAME_WIDTH)} — $detail$origin"
    }

    private companion object {
        const val NAME_WIDTH = 17
    }
}

/**
 * Everything the diagnostics action collected for the project-effective profile. Rendering is
 * pure; [blockingProblems] drives the console error flag and the notification.
 */
internal data class DiagnosticsReport(
    val profile: ToolchainProfile,
    val transferRequired: Boolean,
    val probes: List<ToolProbe>,
    val devices: List<GpuDevice>,
    val mismatch: String?,
    /** Tools the profile's flavor makes non-applicable; rendered as `N/A`, never blocking. */
    val notApplicable: List<String> = emptyList()
) {
    val blockingProblems: Int get() = probes.count { it.required && !it.ok }

    fun render(): String = ToolchainDiagnostics.formatReport(this)
}

/**
 * Pure parsing/formatting for the toolchain diagnostics action: version extraction from real tool
 * output, `nvidia-smi` device rows, `-arch` versus compute capability comparison, and the report
 * text. Keeping it free of IntelliJ/process state lets it be unit-tested without a GPU.
 */
@Suppress("TooManyFunctions")
internal object ToolchainDiagnostics {

    const val PROBE_TIMEOUT_SECONDS = 10
    const val PROBE_TIMEOUT_MS = PROBE_TIMEOUT_SECONDS * 1000

    private val NVCC_RELEASE = Regex("""(?i)\brelease\s+(\d+(?:\.\d+)+)(?:\s*,\s*V(\d+(?:\.\d+)+))?""")
    private val VERSION_TOKEN = Regex("""(?i)\bversion\b[:\s]+v?([0-9][0-9A-Za-z._+\-]*)""")
    private val CUDA_GDB_VERSION = Regex("""(?i)\bcuda-gdb\s+v?([0-9][0-9A-Za-z._+\-]*)""")
    private val GDB_VERSION = Regex("""(?i)\bgdb\b\s*(?:\([^)\n]*\)\s*)?v?([0-9][0-9A-Za-z._+\-]*)""")
    private val SHADERC_VERSION = Regex("""(?i)\bshaderc\s+v?([0-9][0-9A-Za-z._+\-]*)""")
    private val GLSLANG_VERSION = Regex("""(?i)\bglslang\s+(?:version\s*:?\s*)?v?([0-9][0-9A-Za-z._+\-]*)""")
    private val SPIRV_TOOLS_VERSION = Regex("""(?i)\bspirv-tools\s+v?([0-9][0-9A-Za-z._+\-]*)""")
    private val RENDERDOC_VERSION = Regex("""(?i)\brenderdoc(?:cmd)?\s+v?([0-9][0-9A-Za-z._+\-]*)""")
    private val BUILD_TOKEN = Regex("""(?i)\bbuild\s+([0-9][0-9A-Za-z._+\-]*)""")
    private val DRIVER_VERSION = Regex("""(?i)\bdriver\s+version\s*[:=]?\s*([0-9][0-9A-Za-z._+\-]*)""")
    private val COMPUTE_CAPABILITY = Regex("""\d+\.\d+""")
    private val SKIPPED_LINE = Regex("""(?i)^(copyright|licensed|portions copyright)\b""")

    /** Short version string from `tool --version` output, or `null` when nothing is present. */
    fun parseVersion(toolName: String, stdout: String, stderr: String): String? {
        val lines = (stdout + "\n" + stderr).lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !SKIPPED_LINE.containsMatchIn(it) }
            .toList()
        if (lines.isEmpty()) return null

        val patterns = versionPatterns(toolName)
        for (pattern in patterns) {
            for (line in lines) {
                val match = pattern.find(line) ?: continue
                val primary = match.groupValues[1]
                val secondary = match.groupValues.getOrNull(2).orEmpty()
                return if (secondary.isNotBlank()) "$primary (V$secondary)" else primary
            }
        }
        // Unknown shape: keep the first meaningful line instead of dumping the whole output.
        return lines.first().take(MAX_FALLBACK_LENGTH)
    }

    private fun versionPatterns(toolName: String): List<Regex> = when (toolName.lowercase()) {
        "nvcc" -> listOf(NVCC_RELEASE, BUILD_TOKEN, VERSION_TOKEN)
        "cuda-gdb" -> listOf(CUDA_GDB_VERSION, GDB_VERSION, VERSION_TOKEN)
        "glslc" -> listOf(SHADERC_VERSION, VERSION_TOKEN)
        "glslangvalidator", "glslang" -> listOf(GLSLANG_VERSION, VERSION_TOKEN)
        "spirv-dis", "spirv-val" -> listOf(SPIRV_TOOLS_VERSION, VERSION_TOKEN)
        "renderdoccmd" -> listOf(RENDERDOC_VERSION, VERSION_TOKEN)
        else -> listOf(VERSION_TOKEN)
    }

    /** Driver line from `nvidia-smi --version`, e.g. `DRIVER version : 550.54.14`. */
    fun parseDriverVersion(text: String): String? =
        DRIVER_VERSION.find(text)?.groupValues?.get(1)

    /**
     * Rows of `nvidia-smi --query-gpu=name,driver_version,compute_cap,memory.total
     * --format=csv,noheader`. Rows with an unusable name are skipped; `[N/A]` fields become
     * `null`, as happens for `compute_cap` on old drivers.
     */
    fun parseGpuDevices(csv: String): List<GpuDevice> = gpuRows(csv).mapNotNull { fields ->
        val name = fields.firstOrNull()?.cleanCsvValue() ?: return@mapNotNull null
        GpuDevice(
            name = name,
            driverVersion = fields.getOrNull(1)?.cleanCsvValue(),
            computeCapability = fields.getOrNull(2)?.cleanCsvValue()?.takeIf(COMPUTE_CAPABILITY::matches),
            memory = fields.getOrNull(3)?.cleanCsvValue()
        )
    }

    /**
     * Rows of the short query `nvidia-smi --query-gpu=name,compute_cap --format=csv,noheader`.
     * Only the GPU name and compute capability are known, so [GpuDevice.driverVersion] and
     * [GpuDevice.memory] stay `null`. The full four-column parser is unaffected.
     */
    fun parseGpuNameAndCapability(csv: String): List<GpuDevice> = gpuRows(csv).mapNotNull { fields ->
        val name = fields.firstOrNull()?.cleanCsvValue() ?: return@mapNotNull null
        GpuDevice(
            name = name,
            driverVersion = null,
            computeCapability = fields.getOrNull(1)?.cleanCsvValue()?.takeIf(COMPUTE_CAPABILITY::matches),
            memory = null
        )
    }

    /**
     * Normalized compute capability for a profile `-arch` value (`sm_86`, `compute_120a`, `8.6`),
     * or `null` when it is blank/unrecognized. Reuses the occupancy preset parser so the
     * diagnostics and the occupancy hints agree on what an arch means.
     */
    fun targetComputeCapability(arch: String): String? = OccupancyCalculator.computeCapabilityOf(arch)

    /** `true`/`false` when both sides are known, `null` when either side cannot be compared. */
    fun computeCapabilityMatch(arch: String, detected: List<String>): Boolean? {
        val target = targetComputeCapability(arch) ?: return null
        val reported = detected.mapNotNull(::normalizeComputeCapability).distinct()
        if (reported.isEmpty()) return null
        return target in reported
    }

    /**
     * Explicit warning when the profile targets a compute capability no visible GPU reports, e.g.
     * an `sm_86` profile on a `12.0` card. `null` when the arch is unknown or a GPU matches, so
     * the report never claims a mismatch it cannot prove.
     */
    fun computeCapabilityMismatch(arch: String, detected: List<String>): String? {
        if (computeCapabilityMatch(arch, detected) != false) return null
        val target = targetComputeCapability(arch) ?: return null
        val reported = detected.mapNotNull(::normalizeComputeCapability).distinct()
        val label = arch.trim()
        return "WARNING: -arch $label targets compute capability $target, but this machine reports " +
            "${reported.joinToString(" and ")}; kernels built for $label will not run on this GPU."
    }

    /** Builds a probe result from a resolved executable and a finished (or absent) run. */
    @Suppress("LongParameterList")
    fun probeResult(
        name: String,
        required: Boolean,
        executable: String?,
        result: ToolResult?,
        timeoutSeconds: Int = PROBE_TIMEOUT_SECONDS,
        source: ToolSource? = null,
        /** Overrides the default CUDA-flavored "missing" hint, e.g. for Vulkan tools. */
        missingHint: String? = null
    ): ToolProbe {
        if (executable == null) {
            return ToolProbe(
                name,
                required,
                null,
                null,
                missingHint ?: missingHint(name, required),
                timeoutSeconds
            )
        }
        if (result == null) {
            return ToolProbe(name, required, executable, null, "probe could not be started", timeoutSeconds, source)
        }
        if (result.timedOut) {
            return ToolProbe(
                name, required, executable, null, "timed out after $timeoutSeconds s", timeoutSeconds, source
            )
        }
        if (!result.success) {
            return ToolProbe(name, required, executable, null, failureDetail(result), timeoutSeconds, source)
        }
        val version = parseVersion(name, result.stdout, result.stderr)
        return ToolProbe(
            name,
            required,
            executable,
            version,
            if (version == null) "ran but printed no version" else null,
            timeoutSeconds,
            source
        )
    }

    /** One-line reason a failed probe failed: first meaningful stderr/stdout line, else exit code. */
    fun failureDetail(result: ToolResult): String {
        val detail = (result.stderr + "\n" + result.stdout).lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
        return detail?.take(MAX_FAILURE_LENGTH) ?: "exit code ${result.exitCode}"
    }

    fun formatHeader(profile: ToolchainProfile, transferRequired: Boolean): String = buildString {
        appendLine("Profile   : ${ToolchainPresentation.displayName(profile)}")
        appendLine("Backend   : ${profile.kind.name} (${profile.kind.label})")
        if (profile.flavor != ToolchainFlavor.CUDA) {
            appendLine("Flavor    : ${profile.flavor.label} (${profile.flavor.description})")
        }
        if (profile.kind != ToolchainKind.LOCAL) {
            appendLine("Host      : ${hostLabel(profile)}")
        }
        if (profile.flavor.usesCuda) {
            appendLine("-arch     : ${ToolchainPresentation.archLabel(profile)}")
            appendLine("Preset    : ${profile.buildPreset.label} (${profile.buildPreset.nvccFlags.joinToString(" ")})")
            CudaToolkitPaths.toolkitSummary(profile)?.let { appendLine("Toolkit   : $it") }
        }
        if (profile.flavor.usesVulkan) {
            appendLine("Vulkan SDK: ${VulkanToolkitPaths.sdkSummary(profile) ?: "not pinned (PATH / known locations)"}")
        }
        EnvironmentVariables.display(profile.environment)
            .takeIf { it.isNotEmpty() }
            ?.let { appendLine("Env       : $it") }
        appendLine("Transfers : ${if (transferRequired) "on (plugin-managed copies)" else "off"}")
    }

    /** Full console report: header, per-tool lines, driver/GPU section, aggregate result. */
    fun formatReport(report: DiagnosticsReport): String = buildString {
        append(formatHeader(report.profile, report.transferRequired))
        appendLine()
        appendLine("Tools")
        report.probes.forEach { appendLine(it.line()) }
        if (report.notApplicable.isNotEmpty()) {
            appendLine()
            appendLine("Not applicable")
            report.notApplicable.forEach { appendLine("N/A  ${it.padEnd(NAME_WIDTH)} — skipped for this flavor") }
        }
        appendLine()
        appendLine("Driver / GPU")
        appendGpuSection(report.profile, report.devices, report.mismatch)

        val blocking = report.probes.filter { it.required && !it.ok }
        val optionalMissing = report.probes.count { !it.required && !it.ok }
        val suffix = if (optionalMissing > 0) " ($optionalMissing optional tool${plural(optionalMissing)} missing)" else ""
        appendLine()
        when {
            blocking.isNotEmpty() -> {
                val names = blocking.joinToString { it.name }
                append("Result: ${blocking.size} blocking problem${plural(blocking.size)} — $names must be available$suffix.")
            }
            report.mismatch != null ->
                append("Result: no blocking problems, but the profile -arch does not match the GPU (see warning above)$suffix.")
            else -> append("Result: ready — all required tools found$suffix.")
        }
    }

    private fun StringBuilder.appendGpuSection(
        profile: ToolchainProfile,
        devices: List<GpuDevice>,
        mismatch: String?
    ) {
        if (devices.isEmpty()) {
            if (profile.flavor.usesCuda) {
                appendLine("  No GPU details reported (nvidia-smi missing, or its query failed).")
            } else {
                appendLine("  No GPU details reported (Vulkan GPU inventory is not part of this check).")
            }
            return
        }
        devices.firstNotNullOfOrNull { it.driverVersion }?.let { appendLine("  Driver: $it") }
        devices.forEachIndexed { index, gpu ->
            val cc = gpu.computeCapability?.let { " · CC $it" }.orEmpty()
            val memory = gpu.memory?.let { " · $it" }.orEmpty()
            appendLine("  GPU $index: ${gpu.name}$cc$memory")
        }
        when {
            mismatch != null -> appendLine("  $mismatch")
            computeCapabilityMatch(profile.gpuArch, devices.mapNotNull { it.computeCapability }) == true ->
                appendLine("  -arch ${ToolchainPresentation.archLabel(profile)} matches the GPU compute capability.")
            else -> {
                if (targetComputeCapability(profile.gpuArch) != null) {
                    appendLine("  nvidia-smi did not report a compute capability; -arch was not verified.")
                }
            }
        }
    }

    private fun hostLabel(profile: ToolchainProfile): String {
        val remote = profile.remote
        if (remote.host.isBlank()) return "(not configured)"
        val user = remote.user.takeIf { it.isNotBlank() }?.let { "$it@" }.orEmpty()
        val port = if (remote.port in 1..65535 && remote.port != 22) ":${remote.port}" else ""
        return user + remote.host + port
    }

    private fun normalizeComputeCapability(raw: String): String? =
        raw.trim().removeSurrounding("[", "]").trim()
            .takeIf(COMPUTE_CAPABILITY::matches)

    private fun missingHint(name: String, required: Boolean): String =
        if (required) {
            "not found — install the CUDA Toolkit or set $name in the toolchain profile"
        } else {
            "not found (optional)"
        }

    private fun String.cleanCsvValue(): String? =
        trim().removeSurrounding("[", "]").trim()
            .takeIf { it.isNotEmpty() && !it.equals("N/A", ignoreCase = true) }

    /** Split CSV into non-empty rows of trimmed fields; shared by every `--query-gpu` parser. */
    private fun gpuRows(csv: String): List<List<String>> = csv.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { line -> line.split(',').map { it.trim() } }
        .toList()

    private fun plural(count: Int): String = if (count == 1) "" else "s"

    private const val MAX_FAILURE_LENGTH = 120
    private const val MAX_FALLBACK_LENGTH = 100
    private const val NAME_WIDTH = 17
}
