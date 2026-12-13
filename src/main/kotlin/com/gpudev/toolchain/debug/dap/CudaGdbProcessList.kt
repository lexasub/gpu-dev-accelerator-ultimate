/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.dap

import com.gpudev.toolchain.debug.CudaGdbAttachCommand

/**
 * One attach target as reported by `ps` and/or `nvidia-smi`.
 *
 * [name] is the short executable name (`comm` from `ps`, the basename of the compute-app path from
 * `nvidia-smi`), [commandLine] is the full argv when `ps` reported it, and [usedMemory] is the
 * device-memory string from `nvidia-smi` (for example `512 MiB`). [gpu] marks a process that
 * currently owns a CUDA context, which is the best available hint that cuda-gdb can attach usefully.
 */
internal data class CudaGdbProcess(
    val pid: Int,
    val name: String,
    val usedMemory: String? = null,
    val commandLine: String? = null,
    val gpu: Boolean = false
) {
    /** One-line rendering used in error messages and copied diagnostics. */
    fun summary(): String = buildString {
        append(pid)
        append(' ')
        append(name.ifBlank { "?" })
        if (usedMemory != null) {
            append(" (")
            append(usedMemory)
            append(')')
        }
    }
}

/**
 * Pure parsing and selection helpers for cuda-gdb attach discovery.
 *
 * Two independent sources are combined: `nvidia-smi --query-compute-apps` knows which processes hold
 * a CUDA context, while `ps` knows every process (and its full command line). Neither parser starts a
 * process; the discovery runner feeds their stdout here so everything is unit-testable without a
 * GPU or a host.
 */
internal object CudaGdbProcessList {

    /** Full process list. `comm` is truncated by the kernel to 15 characters; `args` is not. */
    val PS_COMMAND: List<String> = listOf("ps", "-eo", "pid,comm,args")

    /** Stable argv tail for the compute-process query; the executable may be a configured path. */
    val NVIDIA_SMI_ARGS: List<String> = listOf(
        "--query-compute-apps=pid,process_name,used_memory",
        "--format=csv,noheader"
    )

    /** Human-readable query shown in error messages and docs. */
    const val NVIDIA_SMI_QUERY: String =
        "nvidia-smi --query-compute-apps=pid,process_name,used_memory --format=csv,noheader"

    /** `nvidia-smi` invocation using a configured executable path, or PATH when it is blank. */
    fun nvidiaSmiCommand(configuredPath: String): List<String> {
        val executable = configuredPath.trim().ifBlank { "nvidia-smi" }
        return listOf(executable) + NVIDIA_SMI_ARGS
    }

    /**
     * Parses `ps -eo pid,comm,args` output (with or without the header row).
     *
     * Rows are matched by their numeric PID, so the `PID COMMAND COMMAND` header and any garbage line
     * are skipped. `comm` is a single token in practice; the full command line is the remaining text.
     */
    fun parsePs(stdout: String): List<CudaGdbProcess> =
        stdout.lineSequence().mapNotNull(::parsePsRow).toList()

    /**
     * Parses `nvidia-smi --query-compute-apps=... --format=csv,noheader` output.
     *
     * `nvidia-smi` quotes fields that contain commas and prints `[N/A]`/`[Not Supported]` when it
     * cannot report a value; both are handled. The same PID can appear once per device, so rows are
     * de-duplicated while keeping the first memory value.
     */
    fun parseNvidiaSmi(stdout: String): List<CudaGdbProcess> {
        val seen = mutableSetOf<Int>()
        return stdout.lineSequence()
            .mapNotNull(::parseNvidiaSmiRow)
            .filter { seen.add(it.pid) }
            .toList()
    }

    /**
     * Combines GPU and general process rows: GPU processes first, then everything else, sorted by PID
     * inside each group. Rows sharing a PID are merged so the GPU entry gains the full command line
     * from `ps` instead of duplicating the row.
     */
    fun merge(gpuProcesses: List<CudaGdbProcess>, allProcesses: List<CudaGdbProcess>): List<CudaGdbProcess> {
        val merged = LinkedHashMap<Int, CudaGdbProcess>()
        for (process in gpuProcesses.filter { it.pid > 0 }) {
            val existing = merged[process.pid]
            merged[process.pid] = if (existing == null) {
                process
            } else {
                existing.copy(
                    name = existing.name.ifBlank { process.name },
                    usedMemory = existing.usedMemory ?: process.usedMemory
                )
            }
        }
        for (process in allProcesses.filter { it.pid > 0 }) {
            val existing = merged[process.pid]
            merged[process.pid] = if (existing == null) {
                process
            } else {
                existing.copy(
                    name = existing.name.ifBlank { process.name },
                    commandLine = process.commandLine ?: existing.commandLine
                )
            }
        }
        return merged.values.sortedWith(
            compareByDescending<CudaGdbProcess> { it.gpu }.thenBy { it.pid }
        )
    }

    /** Case-insensitive substring filter over PID, name and command line, optionally GPU-only. */
    fun filter(
        processes: List<CudaGdbProcess>,
        query: String,
        gpuOnly: Boolean = false
    ): List<CudaGdbProcess> = processes.filter { matches(it, query, gpuOnly) }

    /** Single-process form of [filter], so a table model can decide one row at a time. */
    fun matches(process: CudaGdbProcess, query: String, gpuOnly: Boolean = false): Boolean {
        val needle = query.trim().lowercase()
        val matchesQuery = needle.isEmpty() ||
            process.pid.toString().contains(needle) ||
            process.name.lowercase().contains(needle) ||
            process.commandLine.orEmpty().lowercase().contains(needle)
        val matchesKind = !gpuOnly || process.gpu
        return matchesQuery && matchesKind
    }

    /**
     * Validates typed input against the current list.
     *
     * Numeric problems are always errors (reusing the terminal attach rules). A PID that is merely
     * absent from an already-fetched list is reported too: the list is a snapshot, so the message
     * tells the user to refresh rather than claiming the process does not exist.
     */
    fun selectionError(raw: String, available: List<CudaGdbProcess>): String? {
        CudaGdbAttachCommand.validationError(raw)?.let { return it }
        val pid = CudaGdbAttachCommand.parsePid(raw) ?: return "Enter a valid PID"
        if (available.isEmpty() || available.any { it.pid == pid.toInt() }) return null
        return "PID $pid is not in the listed processes; refresh the list, or enter the PID of a " +
            "process that is already running on the target."
    }

    /** Minimal DAP `attach` argument object to paste into an LSP4IJ/CLion DAP configuration. */
    fun attachJson(pid: Int): String = "{\"pid\":$pid}"

    private val PS_ROW = Regex("^\\s*(\\d+)\\s+(\\S+)(?:\\s+(.*))?$")

    private fun parsePsRow(line: String): CudaGdbProcess? {
        val match = PS_ROW.find(line) ?: return null
        val pid = match.groupValues[1].toIntOrNull() ?: return null
        if (pid <= 0) return null
        val commandLine = match.groupValues[3].trim().takeIf { it.isNotEmpty() }
        return CudaGdbProcess(pid = pid, name = match.groupValues[2], commandLine = commandLine)
    }

    private fun parseNvidiaSmiRow(line: String): CudaGdbProcess? {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("No running processes")) return null
        val fields = splitCsvRow(trimmed)
        val pid = fields.firstOrNull()?.toIntOrNull() ?: return null
        if (pid <= 0) return null
        val reportedName = fields.getOrNull(1)?.takeIf { !isPlaceholder(it) }.orEmpty()
        return CudaGdbProcess(
            pid = pid,
            name = reportedName.substringAfterLast('/').ifBlank { "pid $pid" },
            usedMemory = fields.getOrNull(2)?.takeIf { !isPlaceholder(it) },
            gpu = true
        )
    }

    /** RFC 4180 style field splitting, without the newline handling (rows are passed one by one). */
    private fun splitCsvRow(line: String): List<String> {
        val fields = mutableListOf<String>()
        val current = StringBuilder()
        var quoted = false
        var index = 0
        while (index < line.length) {
            val character = line[index]
            when {
                quoted && character == '"' && line.getOrNull(index + 1) == '"' -> {
                    current.append('"')
                    index++
                }
                character == '"' -> quoted = !quoted
                character == ',' && !quoted -> {
                    fields += current.toString().trim()
                    current.clear()
                }
                else -> current.append(character)
            }
            index++
        }
        fields += current.toString().trim()
        return fields
    }

    private fun isPlaceholder(value: String): Boolean {
        val trimmed = value.trim()
        return trimmed.isEmpty() ||
            trimmed.startsWith("[") ||
            trimmed.equals("N/A", ignoreCase = true) ||
            trimmed.equals("Unknown", ignoreCase = true)
    }
}
