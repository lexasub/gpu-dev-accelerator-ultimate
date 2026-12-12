/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * Places temporary artifacts of a shared-filesystem toolchain inside the mapped project tree.
 *
 * The remote tool writes directly into the mount, so the file is already readable locally through
 * the same [PathMapper]; no transport download is involved. The directory is hidden and disposable.
 * An identity mapping has no local root of its own, so the project base path is used instead.
 */
internal object TemporaryArtifactPath {

    const val DIRECTORY = ".gpudev/tmp"

    /** Directory for shared temporary artifacts, or `null` when neither side names a root. */
    fun directoryFor(mapper: PathMapper, projectBasePath: String?): Path? {
        val root = mapper.localRoot()?.takeIf { it.isNotBlank() }
            ?: projectBasePath?.takeIf { it.isNotBlank() }
            ?: return null
        val base = normalizePath(root).trimEnd('/')
        if (base.isEmpty()) return null
        return File("$base/$DIRECTORY").toPath()
    }

    /**
     * Creates a temporary file under [directoryFor], or `null` when the mapping has no writable
     * local root. Callers fall back to the system temporary directory in that case.
     */
    fun create(
        mapper: PathMapper,
        projectBasePath: String?,
        prefix: String = "gpudev-",
        suffix: String
    ): File? {
        val directory = directoryFor(mapper, projectBasePath) ?: return null
        Files.createDirectories(directory)
        return Files.createTempFile(directory, prefix, suffix).toFile()
    }
}
