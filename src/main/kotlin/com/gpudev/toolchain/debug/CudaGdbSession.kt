/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug

import com.gpudev.hostkit.session.ConsoleLaunchRequest
import com.gpudev.hostkit.session.ConsoleSession
import com.intellij.openapi.project.Project

/**
 * Everything about one interactive console tab except the project: the argv, its working directory,
 * the tab title and the optional source filter/header.
 */
internal typealias CudaGdbLaunchRequest = ConsoleLaunchRequest

/**
 * Launches an interactive cuda-gdb session in a Run tool-window tab.
 *
 * The generic launch mechanics live in [ConsoleSession]; this type keeps the CUDA-facing name that
 * the toolchain actions and run configurations use.
 */
internal object CudaGdbSession {

    /** Starts the session; returns a user-facing error message on failure, or `null` on success. */
    fun launch(project: Project, request: CudaGdbLaunchRequest): String? =
        ConsoleSession.launch(project, request)
}
