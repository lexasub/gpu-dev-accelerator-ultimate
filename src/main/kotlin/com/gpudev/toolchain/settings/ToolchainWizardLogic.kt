/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.settings

import com.gpudev.toolchain.diag.DetectedGpu
import com.gpudev.toolchain.diag.GpuDevice
import com.gpudev.toolchain.diag.ToolchainDiagnostics
import com.gpudev.toolchain.diag.WizardProbeOutcome

/** Steps of the add-toolchain wizard, in the order they appear. */
internal enum class WizardStep(val title: String) {
    LOCATION("Where tools run"),
    CONNECTION("Connection"),
    MAPPING("Path mapping"),
    DETECTION("Detected tools and GPU"),
    FINISH("Name and finish")
}

/** Plain-language answer to "where do the GPU tools run?" shown on the first step. */
internal data class WizardLocation(
    val kind: ToolchainKind,
    val title: String,
    val description: String
)

/** What a finished probe changed in the draft profile; drives the UI's "filled" feedback. */
internal data class DetectionApplication(
    val archFilled: String?,
    val archNeedsChoice: Boolean,
    val filledPaths: List<String>
)

/**
 * Pure decisions of the add-toolchain wizard.
 *
 * Nothing here touches IntelliJ, processes or persisted state: the UI owns a draft
 * [ToolchainProfile] and asks this object which steps exist, what to prefill, and what to warn
 * about. Keeping it separate makes the wizard's behaviour (including cancel semantics, which is
 * simply "the draft is never returned") unit-testable without an IDE or a GPU host.
 */
@Suppress("TooManyFunctions")
internal object ToolchainWizardLogic {

    /** Descending order of "how much is synchronized by someone else" is deliberate: b first. */
    val LOCATIONS: List<WizardLocation> = listOf(
        WizardLocation(
            ToolchainKind.LOCAL,
            "On this machine",
            "Tools run locally. No SSH, no file transfers, no remote paths."
        ),
        WizardLocation(
            ToolchainKind.PLUGIN_SSH_SHARED_FS,
            "Remote host — the project is already synced or mounted",
            "The plugin opens its own SSH connection and assumes the same project is visible on " +
                "the host (NFS/SMB or any shared mount). It never uploads or downloads files."
        ),
        WizardLocation(
            ToolchainKind.CLION_SSH_DEFAULT,
            "Remote host — CLion syncs/deploys the project",
            "CLion owns the SSH connection, path mapping and file transfers; the plugin only runs " +
                "tools through CLion's default SSH toolchain."
        )
    )

    /** Explicit note that the wizard does not offer plugin-managed transfers. */
    const val TRANSFER_NOTE: String =
        "Plugin-managed uploads and downloads are not offered here: option 2 assumes a shared " +
            "filesystem and option 3 leaves transfers to CLion."

    fun stepsFor(kind: ToolchainKind): List<WizardStep> = buildList {
        add(WizardStep.LOCATION)
        if (kind != ToolchainKind.LOCAL) add(WizardStep.CONNECTION)
        if (kind == ToolchainKind.PLUGIN_SSH_SHARED_FS) add(WizardStep.MAPPING)
        add(WizardStep.DETECTION)
        add(WizardStep.FINISH)
    }

    fun nextStep(kind: ToolchainKind, current: WizardStep): WizardStep? {
        val steps = stepsFor(kind)
        return steps.getOrNull(steps.indexOf(current) + 1)
    }

    fun previousStep(kind: ToolchainKind, current: WizardStep): WizardStep? {
        val steps = stepsFor(kind)
        val index = steps.indexOf(current)
        return if (index > 0) steps[index - 1] else null
    }

    /** Mapping is only configurable for the plugin's own SSH backend. */
    fun requiresMapping(kind: ToolchainKind): Boolean = kind == ToolchainKind.PLUGIN_SSH_SHARED_FS

    /** Note shown where a mapping step would be; CLion and local profiles own their paths. */
    fun mappingNote(kind: ToolchainKind): String? = when (kind) {
        ToolchainKind.LOCAL -> "Local tools use local paths as-is; no mapping is needed."
        ToolchainKind.CLION_SSH_DEFAULT ->
            "CLion owns path mapping and deployment for this kind, so no mapping is configured here."
        ToolchainKind.PLUGIN_SSH_SHARED_FS ->
            "The plugin does not transfer files. Choose how local paths translate to the mount."
    }

    /**
     * Applies a location choice to the draft.
     *
     * Plugin-managed transfers are never offered by the wizard, so the flag is always cleared.
     * Mapping only exists for the plugin SSH backend: other kinds reset it to identity (and drop
     * stale roots) so a profile never persists a mapping it will not use.
     */
    fun applyKind(profile: ToolchainProfile, kind: ToolchainKind) {
        profile.kind = kind
        profile.transferRemoteFiles = false
        if (!requiresMapping(kind)) {
            profile.mapping.mode = PathMappingMode.IDENTITY
            profile.mapping.localRoot = ""
            profile.mapping.remoteRoot = ""
        }
    }

    /** Records the chosen GPU tool family; the required/optional sets follow from it. */
    fun applyFlavor(profile: ToolchainProfile, flavor: ToolchainFlavor) {
        profile.flavor = flavor
    }

    /**
     * Switches the mapping mode. Prefix pairs are prefilled from the project base path, but only
     * while a root is still blank, so a second visit never overwrites what the user typed.
     */
    fun applyMappingMode(profile: ToolchainProfile, mode: PathMappingMode, projectBasePath: String?) {
        profile.mapping.mode = mode
        if (mode != PathMappingMode.PREFIX_PAIR) return
        val fallback = projectBasePath.orEmpty()
        if (profile.mapping.localRoot.isBlank()) profile.mapping.localRoot = fallback
        if (profile.mapping.remoteRoot.isBlank()) profile.mapping.remoteRoot = fallback
    }

    /** Structural problem with the connection fields, or `null` when they are usable. */
    fun connectionProblem(profile: ToolchainProfile): String? = when (profile.kind) {
        // CLion owns the connection; the host field is informational there.
        ToolchainKind.LOCAL, ToolchainKind.CLION_SSH_DEFAULT -> null
        ToolchainKind.PLUGIN_SSH_SHARED_FS -> when {
            profile.remote.host.isBlank() -> "Host is required for a plugin SSH toolchain."
            profile.remote.port !in 1..65535 ->
                "Port must be between 1 and 65535 (usually 22)."
            else -> null
        }
    }

    /** Structural problem with the mapping step, or `null` when it is usable. */
    fun mappingProblem(profile: ToolchainProfile): String? {
        if (!requiresMapping(profile.kind)) return null
        if (profile.mapping.mode != PathMappingMode.PREFIX_PAIR) return null
        if (profile.mapping.localRoot.isBlank() || profile.mapping.remoteRoot.isBlank()) {
            return "Prefix mapping needs both a local root and a remote root."
        }
        return null
    }

    /** Everything that must hold before the profile may be created. */
    fun finishProblem(profile: ToolchainProfile): String? = when {
        profile.name.isBlank() -> "Name is required."
        else -> connectionProblem(profile) ?: mappingProblem(profile)
    }

    /**
     * Arch to prefill from detected GPUs. Only an unambiguous single capability is filled, and
     * never over an arch the user already set: several capabilities need an explicit choice.
     */
    fun archPrefill(devices: List<DetectedGpu>, currentArch: String): String? {
        if (currentArch.isNotBlank()) return null
        return devices.singleOrNull()?.arch
    }

    /**
     * Applies probe results to the draft: fills a unique detected arch and any resolved executable
     * path that is still empty. Detected values never overwrite user input.
     */
    fun applyDetection(profile: ToolchainProfile, outcome: WizardProbeOutcome): DetectionApplication {
        val filled = mutableListOf<String>()
        outcome.probes.forEach { probe ->
            val executable = probe.executable ?: return@forEach
            applyProbePath(profile, probe.name, executable, filled)
        }
        val arch = archPrefill(outcome.archChoices, profile.gpuArch)
        if (arch != null) {
            profile.gpuArch = arch
            filled += "-arch"
        }
        return DetectionApplication(
            archFilled = arch,
            archNeedsChoice = outcome.archChoices.size > 1 && profile.gpuArch.isBlank(),
            filledPaths = filled
        )
    }

    private fun applyProbePath(
        profile: ToolchainProfile,
        name: String,
        executable: String,
        filled: MutableList<String>
    ) {
        when (name) {
            "nvcc" -> fill(filled, "nvcc path", { profile.nvccPath }, { profile.nvccPath = it }, executable)
            "ncu" -> fill(filled, "ncu path", { profile.ncuPath }, { profile.ncuPath = it }, executable)
            "nsys" -> fill(filled, "nsys path", { profile.nsysPath }, { profile.nsysPath = it }, executable)
            "compute-sanitizer" -> fill(
                filled, "compute-sanitizer path",
                { profile.sanitizerPath }, { profile.sanitizerPath = it }, executable
            )
            "cuda-gdb" -> fill(
                filled, "cuda-gdb path",
                { profile.cudaGdbPath }, { profile.cudaGdbPath = it }, executable
            )
            "nvidia-smi" -> fill(
                filled, "nvidia-smi path",
                { profile.nvidiaSmiPath }, { profile.nvidiaSmiPath = it }, executable
            )
            "glslc" -> fill(
                filled, "glslc path",
                { profile.glslcPath }, { profile.glslcPath = it }, executable
            )
            "glslangValidator", "glslang" -> fill(
                filled, "glslangValidator path",
                { profile.glslangValidatorPath }, { profile.glslangValidatorPath = it }, executable
            )
            "spirv-dis" -> fill(
                filled, "spirv-dis path",
                { profile.spirvDisPath }, { profile.spirvDisPath = it }, executable
            )
            "spirv-val" -> fill(
                filled, "spirv-val path",
                { profile.spirvValPath }, { profile.spirvValPath = it }, executable
            )
            "vulkaninfo" -> fill(
                filled, "vulkaninfo path",
                { profile.vulkanInfoPath }, { profile.vulkanInfoPath = it }, executable
            )
            "renderdoccmd" -> fill(
                filled, "renderdoccmd path",
                { profile.renderdocPath }, { profile.renderdocPath = it }, executable
            )
        }
    }

    /** Mismatch warning between the profile's `-arch` and the GPUs actually reported. */
    fun mismatchWarning(profile: ToolchainProfile, devices: List<GpuDevice>): String? =
        ToolchainDiagnostics.computeCapabilityMismatch(
            profile.gpuArch,
            devices.mapNotNull { it.computeCapability }
        )

    /**
     * One-line hint for the `-arch` field: what was detected, whether a choice is still needed, or
     * that the chosen arch does not match.
     */
    fun archHint(profile: ToolchainProfile, devices: List<GpuDevice>): String? {
        if (devices.isEmpty()) return null
        val capabilities = devices.mapNotNull { it.computeCapability }.distinct()
        if (capabilities.isEmpty()) return null
        mismatchWarning(profile, devices)?.let { return it }
        if (profile.gpuArch.isNotBlank()) {
            return if (ToolchainDiagnostics.computeCapabilityMatch(profile.gpuArch, capabilities) == true) {
                "-arch ${profile.gpuArch} matches a compute capability reported by this machine."
            } else {
                "-arch ${profile.gpuArch} could not be compared with the compute capabilities " +
                    "reported by this machine."
            }
        }
        return if (capabilities.size == 1) {
            "This machine reports compute capability ${capabilities.single()}; -arch is empty (nvcc default)."
        } else {
            "This machine reports ${capabilities.size} compute capabilities (${capabilities.joinToString()}); " +
                "choose the one nvcc should target."
        }
    }

    /**
     * Failure text that must stay visible but does not block Finish: an unreachable host means
     * nothing was detected, and a missing required tool means the profile will not build yet.
     */
    fun probeWarning(outcome: WizardProbeOutcome): String? {
        if (!outcome.connected) {
            return "Connection failed, so nothing was detected. Fix the connection and test again."
        }
        val missing = outcome.missingRequired
        if (missing.isNotEmpty()) {
            val names = missing.joinToString { it.name }
            return "Required tool(s) not found on the target: $names. The profile can still be " +
                "saved, but builds will fail until it is installed or its path is set below."
        }
        return null
    }

    /**
     * Suggested profile name: detected GPU, then host, then a neutral fallback, with a short suffix
     * naming the synchronization model. Only ever a starting value; the user can edit it.
     */
    fun suggestedName(
        devices: List<DetectedGpu>,
        kind: ToolchainKind,
        host: String,
        fallback: String
    ): String {
        val base = devices.firstOrNull()?.let { shortGpuName(it.name) }
            ?: host.trim().takeIf { it.isNotBlank() }
            ?: fallback.ifBlank { "New toolchain" }
        val suffix = when (kind) {
            ToolchainKind.LOCAL -> ""
            ToolchainKind.PLUGIN_SSH_SHARED_FS -> " (shared FS)"
            ToolchainKind.CLION_SSH_DEFAULT -> " (CLion SSH)"
        }
        return (base + suffix).take(MAX_NAME_LENGTH)
    }

    private fun shortGpuName(name: String): String =
        name.replace(Regex("(?i)^NVIDIA\\s+"), "")
            .replace(Regex("(?i)^GeForce\\s+"), "")
            .trim()
            .ifBlank { "GPU" }

    private fun fill(
        filled: MutableList<String>,
        label: String,
        current: () -> String,
        set: (String) -> Unit,
        detected: String
    ) {
        if (current().isNotBlank() || detected.isBlank()) return
        set(detected)
        filled += label
    }

    private const val MAX_NAME_LENGTH = 80
}
