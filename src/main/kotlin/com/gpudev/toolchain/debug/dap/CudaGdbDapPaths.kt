/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.dap

import com.gpudev.toolchain.exec.PathMapper
import java.nio.file.Path

/**
 * Pure path translation used by the shared-filesystem DAP plan for both launch and attach.
 *
 * A relative path or a bare command name is passed through untouched so the remote shell resolves it;
 * only absolute paths must be covered by the mapper. Extracted from the LSP4IJ factory so the shape
 * (adapter script, cuda-gdb, program, cwd, program arguments) is unit-testable without a host.
 */
internal object CudaGdbDapPaths {

    fun isAbsolutePath(value: String): Boolean {
        if (value.startsWith("/")) return true
        return value.length >= 3 && value[1] == ':' && value[0].isLetter() &&
            (value[2] == '/' || value[2] == '\\')
    }

    /** Remote view of [path], or `null` when an absolute path is outside the mapping. */
    fun toRemoteOrNull(mapper: PathMapper, path: String): String? =
        if (isAbsolutePath(path)) mapper.toRemote(path) else path

    /** Remote view of [path]; throws an actionable message when an absolute path is unmapped. */
    fun requireRemote(mapper: PathMapper, path: String, host: String): String =
        toRemoteOrNull(mapper, path) ?: error(CudaGdbDapRemoteSupport.unmapped(path, host))

    /** Remote view of the extracted adapter script that lives in the shared tree. */
    fun adapterScript(mapper: PathMapper, localScript: Path, host: String): String =
        requireRemote(mapper, localScript.toString(), host)

    /** Mapper for the DAP `program` argument; blank programs are rejected before this is called. */
    fun programMapper(mapper: PathMapper, host: String): (String) -> String =
        { program -> requireRemote(mapper, program, host) }

    /** Mapper for the DAP `cwd` argument. */
    fun cwdMapper(mapper: PathMapper, host: String): (String) -> String =
        { directory -> requireRemote(mapper, directory, host) }
}
