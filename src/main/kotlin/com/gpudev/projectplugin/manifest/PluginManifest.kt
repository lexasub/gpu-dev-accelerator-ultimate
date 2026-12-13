/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.manifest

import com.gpudev.projectplugin.model.ValidationIssue

/**
 * Parsed `plugin.json`. Strict by design: unknown keys, missing required fields and payloads that
 * disagree with [provides] are errors, never silent no-ops.
 */
data class PluginManifest(
    val id: String,
    val name: String,
    val apiVersion: Int,
    val requiresGpuDev: String?,
    val provides: List<String>,
    val commands: Map<String, PluginCommand>,
    val kernels: String?,
    val presets: String?,
    val transport: String?
) {
    companion object {
        const val API_VERSION: Int = 1
        const val FILE_NAME: String = "plugin.json"

        /** Every top-level key the parser accepts. Anything else is an error. */
        val KNOWN_KEYS: Set<String> = setOf(
            "id", "name", "apiVersion", "requiresGpuDev", "provides",
            "commands", "kernels", "presets", "transport"
        )

        /** Capability names accepted in [provides]. `commands` is declared by the [commands] key. */
        val KNOWN_CAPABILITIES: Set<String> = setOf("kernels", "presets", "transport")
    }
}

/** One declared process. `argv` is executed without a shell. */
data class PluginCommand(
    val argv: List<String>,
    val workdir: String,
    val timeoutMs: Long,
    val outputs: List<String>
) {
    companion object {
        const val MIN_TIMEOUT_MS: Long = 1_000
        const val MAX_TIMEOUT_MS: Long = 1_800_000
    }
}

/** Result of reading and parsing a manifest. */
sealed interface ManifestParseResult {
    data class Ok(val manifest: PluginManifest) : ManifestParseResult
    data class Failed(val issues: List<ValidationIssue>) : ManifestParseResult
}
