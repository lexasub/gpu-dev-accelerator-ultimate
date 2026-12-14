/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.presets

import java.nio.file.Files
import java.nio.file.Path

/** Result of resolving a profiler preset into prefill data. */
sealed interface PresetPrefillResult {
    data class Ok(
        val profiler: ProfilerPreset,
        val run: RunPreset,
        val program: Path,
        val args: List<String>,
        val options: Map<String, String>,
        val programExists: Boolean
    ) : PresetPrefillResult {
        val toolName: String get() = profiler.tool.wireName
    }

    data class Failed(val message: String) : PresetPrefillResult
}

/**
 * Resolves a profiler preset id against a parsed [PresetCatalog].
 *
 * Never throws: an unknown profiler, a missing target run or a blank program becomes
 * [PresetPrefillResult.Failed]. A relative program is resolved against [projectRoot] and
 * normalized; an absolute program is kept as an absolute, normalized path. Arguments are
 * passed through unchanged as a list.
 */
object PresetPrefill {

    fun resolve(catalog: PresetCatalog, profilerId: String, projectRoot: Path): PresetPrefillResult {
        val profiler = catalog.profilers.firstOrNull { it.id == profilerId }
            ?: return PresetPrefillResult.Failed("unknown profiler preset '$profilerId'")
        val run = catalog.runs.firstOrNull { it.id == profiler.target }
            ?: return PresetPrefillResult.Failed(
                "profiler preset '$profilerId' targets unknown run '${profiler.target}'"
            )
        val program = resolveProgram(run.program, projectRoot)
            ?: return PresetPrefillResult.Failed(
                "run '${run.id}' has an invalid program path '${run.program}'"
            )
        return PresetPrefillResult.Ok(
            profiler = profiler,
            run = run,
            program = program,
            args = run.args,
            options = profiler.options,
            programExists = exists(program)
        )
    }

    private fun resolveProgram(program: String, projectRoot: Path): Path? {
        if (program.isBlank()) return null
        val raw = runCatching { Path.of(program) }.getOrNull() ?: return null
        val resolved = if (raw.isAbsolute) raw.normalize() else projectRoot.resolve(raw).normalize()
        return resolved
    }

    private fun exists(program: Path): Boolean =
        runCatching { Files.exists(program) }.getOrDefault(false)
}
