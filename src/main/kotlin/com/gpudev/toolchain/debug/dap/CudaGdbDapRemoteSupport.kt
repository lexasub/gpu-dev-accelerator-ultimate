/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.dap

/**
 * User-facing messages shared by every DAP entry point (LSP4IJ factory, discovery, settings UI).
 *
 * Keeping them here means the CLion refusal, a missing host and an unmapped path read the same in
 * the run-configuration diagnostics, the process picker and the docs.
 */
internal object CudaGdbDapRemoteSupport {

    const val DOCS_PATH: String = "docs/dap/cuda-gdb-dap.md"

    /**
     * Deliberate decision: a CLion *default* SSH toolchain cannot host this DAP adapter.
     *
     * The adapter is a Python program (`cuda_gdb_dap_adapter.py`) that must exist next to a working
     * `cuda-gdb` on the machine that runs the debuggee, and it must stay attached to an interactive
     * stdio session for the whole debug run. CLion's deployment API copies project files but does not
     * deploy arbitrary plugin resources, does not provide a plugin-owned PTY, and remaps paths in a
     * way the DAP stdio command cannot express. A half-implemented upload would therefore fail later
     * with an opaque error, so the refusal is explicit and points at the supported alternative.
     */
    val CLION_REFUSAL: String = buildString {
        append("The active CLion toolchain is remote, which this DAP path does not support: the ")
        append("cuda_gdb_dap_adapter.py adapter and cuda-gdb must both exist on the remote host, and ")
        append("CLion's deployment API only synchronizes project files — it cannot deploy plugin ")
        append("resources or keep an interactive stdio debug session open. Select a Local toolchain, ")
        append("or a Plugin SSH (shared filesystem) toolchain whose project is mounted at the same ")
        append("path on both machines. See ")
        append(DOCS_PATH)
        append(" (#clion-ssh-toolchain-without-a-shared-filesystem).")
    }

    fun missingHost(profileName: String): String =
        "Set the host for toolchain \"$profileName\" in Settings | Tools | GPU Dev Accelerator."

    /**
     * A shared-filesystem mapping is the one thing the DAP path cannot work around: the adapter
     * script, the executable and cwd are handed to the remote shell verbatim.
     */
    fun unmapped(path: String, host: String): String =
        "No shared-filesystem path mapping for '$path' on '$host'; check this toolchain's local and " +
            "remote roots in Settings | Tools | GPU Dev Accelerator. The DAP adapter needs the same " +
            "absolute path on both machines (see $DOCS_PATH)."
}
