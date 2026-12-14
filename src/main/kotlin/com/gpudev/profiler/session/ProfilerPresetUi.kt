/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.session

import com.gpudev.projectplugin.load.PluginDirectory
import com.gpudev.projectplugin.load.PluginStatus
import com.gpudev.projectplugin.load.ProjectPluginService
import com.gpudev.projectplugin.presets.PresetCatalog
import com.gpudev.projectplugin.presets.PresetCatalogParser
import com.gpudev.projectplugin.presets.PresetParseResult
import com.gpudev.projectplugin.presets.PresetPrefill
import com.gpudev.projectplugin.presets.PresetPrefillResult
import com.gpudev.projectplugin.presets.ProfilerTool
import com.intellij.openapi.project.Project
import com.intellij.util.execution.ParametersListUtil
import java.nio.file.Path

/** Whether the attached project plugin offers profiler presets for the dialog. */
sealed interface PluginPresetAvailability {
    /** The plugin is loaded and exposes a valid catalog with profiler presets. */
    data class Available(
        val pluginName: String,
        val catalog: PresetCatalog
    ) : PluginPresetAvailability

    /** A plugin is attached but its presets payload cannot be offered; [hint] explains why. */
    data class Unavailable(val hint: String) : PluginPresetAvailability

    /** No plugin is attached, or the plugin does not declare presets at all. */
    data object None : PluginPresetAvailability
}

/** Prefilled dialog values resolved from one profiler preset. */
sealed interface PluginPresetPrefillResult {
    data class Ok(
        val presetId: String,
        val tool: ProfilerSessionTool,
        val executable: String,
        val arguments: String,
        val workingDirectory: String,
        val ncuSet: String?,
        val nsysTrace: String?,
        val programExists: Boolean
    ) : PluginPresetPrefillResult

    data class Failed(val message: String) : PluginPresetPrefillResult
}

/**
 * Pure adapter between the project plugin's preset catalog and the profiler session dialog.
 *
 * Loading and resolving never throw; missing files, broken manifests or invalid presets become
 * [PluginPresetAvailability.Unavailable] or [PluginPresetPrefillResult.Failed]. The preset path only
 * fills form fields and never launches or validates a program against the toolchain.
 */
private fun loadPresets(dir: java.nio.file.Path, pluginName: String, payload: String): PluginPresetAvailability {
    val text = PluginDirectory(dir).readText(payload) ?: return PluginPresetAvailability.Unavailable(
        "Plugin presets payload '$payload' is missing or unreadable."
    )
    return when (val parsed = PresetCatalogParser().parse(text)) {
        is PresetParseResult.Failed -> PluginPresetAvailability.Unavailable(
            "Plugin presets payload is invalid: ${parsed.issues.firstOrNull()?.message ?: "unknown error"}."
        )
        is PresetParseResult.Ok -> if (parsed.catalog.profilers.isEmpty()) {
            PluginPresetAvailability.Unavailable("Plugin presets payload declares no profiler presets.")
        } else {
            PluginPresetAvailability.Available(pluginName, parsed.catalog)
        }
    }
}

object PluginPresetSupport {

    fun forProject(project: Project): PluginPresetAvailability = runCatching {
        val service = ProjectPluginService.getInstance(project)
        val status = service.status() ?: service.pluginDir()?.let { service.reload() }
        fromStatus(status)
    }.getOrElse { failure ->
        PluginPresetAvailability.Unavailable(
            "Could not read plugin presets: ${failure.message ?: failure::class.java.simpleName}"
        )
    }

    fun fromStatus(status: PluginStatus?): PluginPresetAvailability {
        val manifest = status?.manifest
        return when {
            status == null -> PluginPresetAvailability.None
            !status.loaded -> PluginPresetAvailability.Unavailable(
                "Attached plugin is not loaded; profiler presets are unavailable."
            )
            manifest == null -> PluginPresetAvailability.Unavailable(
                "Plugin manifest is missing; profiler presets are unavailable."
            )
            manifest.presets.isNullOrBlank() -> PluginPresetAvailability.None
            else -> loadPresets(status.dir, manifest.name, manifest.presets.orEmpty())
        }
    }

    fun profilerIds(availability: PluginPresetAvailability.Available): List<String> =
        availability.catalog.profilers.map { it.id }.distinct()

    fun resolvePrefill(
        catalog: PresetCatalog,
        presetId: String,
        projectRoot: Path
    ): PluginPresetPrefillResult = runCatching {
        when (val resolved = PresetPrefill.resolve(catalog, presetId, projectRoot)) {
            is PresetPrefillResult.Failed -> PluginPresetPrefillResult.Failed(resolved.message)
            is PresetPrefillResult.Ok -> PluginPresetPrefillResult.Ok(
                presetId = presetId,
                tool = when (resolved.profiler.tool) {
                    ProfilerTool.NCU -> ProfilerSessionTool.NCU
                    ProfilerTool.NSYS -> ProfilerSessionTool.NSYS
                },
                executable = resolved.program.toString(),
                arguments = ParametersListUtil.join(resolved.args),
                workingDirectory = projectRoot.toString(),
                ncuSet = resolved.options["ncuSet"],
                nsysTrace = resolved.options["nsysTrace"],
                programExists = resolved.programExists
            )
        }
    }.getOrElse { failure ->
        PluginPresetPrefillResult.Failed(
            "could not resolve preset '$presetId': ${failure.message ?: failure::class.java.simpleName}"
        )
    }
}
