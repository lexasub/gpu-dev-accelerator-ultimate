/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.validate

import com.gpudev.projectplugin.model.Severity
import com.gpudev.projectplugin.model.ValidationIssue

/**
 * Everything [PluginValidator] found in one plugin directory.
 *
 * Errors disable the plugin; warnings are informational. [isValid] is exactly "no errors", so a
 * plugin that only produced warnings still loads.
 */
data class ValidationReport(val issues: List<ValidationIssue>) {
    val errors: List<ValidationIssue> = issues.filter { it.severity == Severity.ERROR }
    val warnings: List<ValidationIssue> = issues.filter { it.severity == Severity.WARNING }
    val hasErrors: Boolean = errors.isNotEmpty()
    val isValid: Boolean = !hasErrors
}
