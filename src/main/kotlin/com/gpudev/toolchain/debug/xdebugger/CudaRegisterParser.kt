/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

/**
 * Parses the console output of `info registers`.
 *
 * cuda-gdb uses the gdb register format, typically:
 * `R0             0x0     0` or `pc  0x...  0x... <symbol+off>`.
 * The parser is line-oriented and skips headers/malformed lines so one odd row does not hide the rest.
 */
internal object CudaRegisterParser {

    private val REGISTER_LINE = Regex(
        """^\s*\$?([A-Za-z_][A-Za-z0-9_.]*)\s+(0x[0-9a-fA-F]+|\d+)(?:\s+(.*\S))?\s*$"""
    )

    fun parse(text: String): List<CudaRegister> = text.lineSequence()
        .mapNotNull(::parseLine)
        .toList()

    private fun parseLine(line: String): CudaRegister? {
        val trimmed = line.trimEnd()
        if (trimmed.isBlank()) return null
        if (trimmed.startsWith("Register") || trimmed.startsWith("===")) return null
        val match = REGISTER_LINE.matchEntire(trimmed) ?: return null
        val name = match.groupValues[1]
        val hexValue = match.groupValues[2]
        val decoded = match.groupValues[3].trim()
        return CudaRegister(name = name, hexValue = hexValue, decoded = decoded)
    }
}
