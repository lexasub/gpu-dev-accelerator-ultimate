/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

/** A source breakpoint as cuda-gdb sees it: a path it can open and a 1-based line. */
internal data class CudaBreakpointSite(val path: String, val line: Int) {

    /** `path:line`, the location form `-break-insert` accepts. */
    val location: String get() = "$path:$line"
}

/**
 * Formats and parses the MI breakpoint commands. Pure: no IDE, no process.
 *
 * The plugin never builds `break`/`clear` console text: MI is the only transport the session owns,
 * so the same commands work locally and over the plugin SSH shell.
 */
internal object CudaBreakpointCommands {

    /** `-f` keeps the breakpoint pending when its library is not loaded yet. */
    const val INSERT_PENDING = "-break-insert -f"

    fun insert(site: CudaBreakpointSite): String = "$INSERT_PENDING \"${escape(site.location)}\""

    fun delete(number: Long): String = "-break-delete $number"

    /** `bkpt={number="2",…}` from a `^done` body, or `null` for any other reply. */
    fun breakpointNumber(body: String): Long? =
        NUMBER.find(body)?.groupValues?.getOrNull(1)?.toLongOrNull()

    /** IDE lines are 0-based; GDB counts from 1. */
    fun site(path: String, zeroBasedLine: Int): CudaBreakpointSite =
        CudaBreakpointSite(path, zeroBasedLine.coerceAtLeast(0) + 1)

    private fun escape(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")

    private val NUMBER = Regex("""\bbkpt=\{number="(\d+)"""")
}
