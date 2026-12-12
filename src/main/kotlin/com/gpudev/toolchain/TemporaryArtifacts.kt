/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain

import com.gpudev.toolchain.exec.TemporaryArtifactPath
import com.gpudev.toolchain.settings.ToolchainKind
import com.intellij.openapi.project.Project
import java.io.File
import java.nio.file.Files

/**
 * Chooses where a disposable artifact of the active toolchain may live.
 *
 * With a plugin SSH shared mount the file lives in `<mapped root>/.gpudev/tmp`, so the remote tool
 * writes it directly and the caller reads the same inode locally; no download is needed. Every
 * other backend keeps the historical system temporary directory, because its transport uploads
 * and downloads artifacts itself.
 */
internal object TemporaryArtifacts {

    fun forProject(project: Project, suffix: String): File {
        val resolved = ToolchainResolver.resolve(project)
        if (resolved.profile.kind == ToolchainKind.PLUGIN_SSH_SHARED_FS && resolved.usesSharedFilesystem) {
            TemporaryArtifactPath.create(resolved.mapper, project.basePath, suffix = suffix)?.let { return it }
        }
        return Files.createTempFile("gpudev-", suffix).toFile()
    }
}
