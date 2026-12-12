/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.actions

import com.gpudev.toolchain.ResolvedToolchain
import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.toolchain.settings.ToolchainPresentation

/**
 * Notifications shared by the interactive cuda-gdb actions ("Debug with cuda-gdb" and
 * "Attach cuda-gdb to PID…").
 *
 * Both actions resolve cuda-gdb the same way, so refusing a CLion remote toolchain or explaining a
 * missing binary must not drift between them. Keeping the wording here makes that impossible.
 */
internal object CudaGdbMessages {

    data class Text(val title: String, val message: String)

    fun clionRemoteRefusal(): Text = Text(
        "Interactive cuda-gdb needs the plugin SSH backend",
        "The active CLion toolchain is remote and CLion's deployment API only runs captured commands, " +
            "so it cannot host an interactive debugger. Create a \"Plugin SSH (shared filesystem)\" " +
            "toolchain for the same host and select it for this project."
    )

    fun missingHost(resolved: ResolvedToolchain): Text = Text(
        "Plugin SSH toolchain has no host",
        "Set the host for toolchain \"${ToolchainPresentation.displayName(resolved.profile)}\" in " +
            "Settings | Tools | GPU Dev Accelerator."
    )

    fun missingCudaGdb(resolved: ResolvedToolchain): Text {
        val host = resolved.profile.remote.host.trim().takeIf {
            resolved.profile.kind != ToolchainKind.LOCAL && it.isNotEmpty()
        }
        val message = if (host == null) {
            "Install the CUDA Toolkit and add cuda-gdb to PATH, or set its path in " +
                "Settings | Tools | GPU Dev Accelerator."
        } else {
            "Install the CUDA Toolkit on '$host' so a non-interactive SSH shell can run cuda-gdb, or set " +
                "its path in toolchain \"${ToolchainPresentation.displayName(resolved.profile)}\"."
        }
        return Text("cuda-gdb not found", message)
    }
}
