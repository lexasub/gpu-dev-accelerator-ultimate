/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.load

import java.util.LinkedHashSet

/**
 * The `{name}` substitution language used by plugin command argv.
 *
 * Only [ALLOWED_PLACEHOLDERS] can ever be replaced, so a manifest cannot smuggle in arbitrary
 * values. Unknown tokens are left verbatim for the user to inspect instead of silently vanishing,
 * and doubled braces (`{{`/`}}`) are treated as literal text.
 */
object CommandTemplate {
    /** The only placeholders a plugin may use in `commands.<name>.argv`. */
    val ALLOWED_PLACEHOLDERS: Set<String> = linkedSetOf("log", "out", "project", "plugin", "temp")

    /** `{{` and `}}` literally, or a single `{name}` token whose name lands in group 1. */
    private val TOKEN: Regex = Regex("\\{\\{|\\}\\}|\\{([^{}]+)\\}")

    /**
     * Every `{name}` token found in [argv], in first-seen order and without duplicates.
     * Tokens from doubled braces are not reported, mirroring [render].
     */
    fun placeholders(argv: List<String>): Set<String> {
        val found = LinkedHashSet<String>()
        for (arg in argv) {
            for (match in TOKEN.findAll(arg)) {
                val name = match.groupValues[1]
                if (name.isNotEmpty()) found.add(name)
            }
        }
        return found
    }

    /**
     * Allowed placeholders still present verbatim in [argv], in first-seen order and without
     * duplicates. Unknown tokens and doubled braces are ignored, so this reports exactly the
     * allowed values that [render] could not substitute.
     */
    fun unresolved(argv: List<String>): Set<String> {
        val found = LinkedHashSet<String>()
        for (name in placeholders(argv)) {
            if (name in ALLOWED_PLACEHOLDERS) found.add(name)
        }
        return found
    }

    /**
     * Replaces allowed placeholders in [argv] using [vars], leaving everything else untouched:
     * unknown names, doubled braces and text outside braces.
     *
     * An allowed placeholder missing from [vars] stays verbatim, so an unresolved value is visible
     * in the command rather than turning into an empty argument.
     */
    fun render(argv: List<String>, vars: Map<String, String>): List<String> = argv.map { renderArg(it, vars) }

    private fun renderArg(arg: String, vars: Map<String, String>): String = TOKEN.replace(arg) { match ->
        val name = match.groupValues[1]
        val replacement = if (name.isNotEmpty() && name in ALLOWED_PLACEHOLDERS) vars[name] else null
        replacement ?: match.value
    }
}
