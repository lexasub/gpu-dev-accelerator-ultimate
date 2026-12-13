/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.model

/** How bad a [ValidationIssue] is. Warnings never disable a plugin; errors do. */
enum class Severity { ERROR, WARNING }

/**
 * One problem found while parsing or validating a plugin.
 *
 * [path] is a stable, human-readable locator such as `plugin.json`, `plugin.json:id` or
 * `data/kernels.json:patterns[2].regex`, so a user can jump straight to the offending file.
 */
data class ValidationIssue(
    val severity: Severity,
    val path: String,
    val message: String
) {
    override fun toString(): String = "${severity.name.lowercase()}: $path: $message"
}
