/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.manifest

/**
 * Rules for a plugin identifier.
 *
 * An id is 2..32 characters, starts with a lowercase letter or digit and continues with
 * lowercase letters, digits or hyphens. The id doubles as a directory name and a registry key,
 * so it stays free of separators, dots and uppercase letters.
 */
object PluginId {

    /** `^[a-z0-9][a-z0-9-]{1,31}$` — one leading character plus 1..31 continuation characters. */
    val PATTERN: Regex = Regex("^[a-z0-9][a-z0-9-]{1,31}$")

    /** True when [raw] is a well-formed plugin id. Never throws; blank input is simply invalid. */
    fun isValid(raw: String): Boolean = PATTERN.matches(raw)
}
