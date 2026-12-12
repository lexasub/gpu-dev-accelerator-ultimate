/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.tools

/** One validated `KEY=value` entry from a toolchain profile's environment list. */
internal data class EnvironmentVariable(val name: String, val value: String) {

    /** Value as it may be shown: secret-looking names are masked (see [CommandRedaction]). */
    val displayedValue: String
        get() = if (CommandRedaction.isSecretName(name)) CommandRedaction.MASK else value

    /** Shell assignment with the value quoted for the target shell. */
    fun assignment(quote: (String) -> String): String = "$name=${quote(displayedValue)}"

    /** Canonical persisted form; values are kept verbatim after the first `=`. */
    fun normalizedEntry(): String = "$name=$value"
}

/**
 * Parsing, validation and rendering for per-profile environment variables.
 *
 * Entries are ordered `KEY=value` strings. Parsing is deliberately total (never throws): malformed
 * and duplicate entries are dropped, the first value of a duplicate key winning, so a hand-edited
 * XML file or an in-flight edit can never break a run. The editor uses [problems] to show what was
 * rejected before [parse] silently filters it out.
 */
internal object EnvironmentVariables {

    private val NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")

    /** Valid, unique entries in their original order. Blank lines are ignored. */
    fun parse(entries: Iterable<String>): List<EnvironmentVariable> {
        val seen = mutableSetOf<String>()
        return entries.mapNotNull(::parseEntry).filter { seen.add(it.name) }
    }

    private fun parseEntry(raw: String): EnvironmentVariable? {
        val line = raw.trim()
        if (line.isEmpty()) return null
        val equals = line.indexOf('=')
        if (equals <= 0) return null
        val name = line.substring(0, equals).trim()
        if (!isValidName(name)) return null
        return EnvironmentVariable(name, line.substring(equals + 1))
    }

    /** Canonical persisted entries: valid, unique, trimmed of blank lines. */
    fun normalize(entries: Iterable<String>): List<String> = parse(entries).map { it.normalizedEntry() }

    /** User-facing reasons an entry cannot be used; empty when [parse] would keep everything. */
    fun problems(entries: Iterable<String>): List<String> {
        val result = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        entries.forEachIndexed { index, raw ->
            val line = raw.trim()
            if (line.isEmpty()) return@forEachIndexed
            val number = index + 1
            val equals = line.indexOf('=')
            when {
                equals < 0 -> result += "line $number: expected KEY=value"
                equals == 0 -> result += "line $number: variable name is empty"
                else -> {
                    val name = line.substring(0, equals).trim()
                    when {
                        name.isEmpty() -> result += "line $number: variable name is empty"
                        !isValidName(name) ->
                            result += "line $number: invalid name '$name' (use letters, digits and _)"
                        !seen.add(name) -> result += "line $number: duplicate $name (first value is kept)"
                    }
                }
            }
        }
        return result
    }

    fun isValidName(name: String): Boolean = NAME.matches(name)

    /** POSIX-style `KEY='value'` assignments, already redacted; empty when nothing is valid. */
    fun assignments(entries: Iterable<String>, quote: (String) -> String): String =
        parse(entries).joinToString(" ") { it.assignment(quote) }

    /**
     * Windows `cmd.exe` equivalent of the prefix: `set "KEY=value"`. Embedded quotes are doubled;
     * `%VAR%` is deliberately not expanded or escaped, matching the local command-line renderer.
     */
    fun windowsSetCommands(entries: Iterable<String>): String =
        parse(entries).joinToString(" && ") { variable ->
            "set \"${variable.name}=${variable.displayedValue.replace("\"", "\"\"")}\""
        }

    /** Compact redacted form for diagnostics, e.g. `CUDA_VISIBLE_DEVICES=0, HF_TOKEN=***`. */
    fun display(entries: Iterable<String>): String =
        parse(entries).joinToString(", ") { "${it.name}=${it.displayedValue}" }
}
