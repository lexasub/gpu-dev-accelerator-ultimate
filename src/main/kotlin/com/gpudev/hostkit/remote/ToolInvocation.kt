/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.hostkit.remote

import java.io.File

internal enum class ToolArtifactKind { INPUT, OUTPUT, TEMPORARY_OUTPUT, INTERMEDIATE_OUTPUT, PATH_REFERENCE }

internal data class ToolArtifact(val file: File, val kind: ToolArtifactKind)

/**
 * Where a transport keeps temporary and intermediate artifacts.
 *
 * [TRANSFER] is the historical behaviour: the transport allocates a remote temp file, downloads
 * temporary outputs, and removes everything afterwards. [SHARED] means the remote tool writes
 * into a shared mount, so the artifact path is mapped instead of transferred and no download is
 * performed. Transports that do not opt in keep [TRANSFER].
 */
internal enum class TempArtifactPolicy { TRANSFER, SHARED }

/**
 * Paths in [commands] must match declared [artifacts] exactly. Remote transfers for project files
 * are opt-in; temporary outputs are retrieved and removed, while intermediates are cleanup-only.
 *
 * An invocation is deliberately domain-free: the caller supplies the argv, the directories and the
 * artifacts, so the same contract serves a compiler, a profiler or a debugger.
 */
internal data class ToolInvocation(
    val command: List<String>,
    val workDir: File? = null,
    val artifacts: List<ToolArtifact> = emptyList(),
    val followUpCommands: List<List<String>> = emptyList(),
    /** Ordered `KEY=value` entries; the caller merges in the active target's environment. */
    val environment: List<String> = emptyList()
) {
    val commands: List<List<String>> get() = listOf(command) + followUpCommands
}
