/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.dap

/**
 * Builds the local `ssh` argv for the DAP stdio channel.
 *
 * The DAP channel is a framed stdin/stdout pipe, not an interactive terminal. Allocating a remote
 * pseudo-terminal (`ssh -tt`) makes the remote PTY echo the client's own JSON back on stdout and
 * translate line endings, which corrupts the DAP stream. gdb/MI works without a tty, so the DAP
 * plan passes `-T` and keeps the raw pipe; interactive cuda-gdb sessions keep using their own
 * `-tt` command builders.
 */
internal object CudaGdbDapSsh {

    /** Disable remote PTY allocation for the DAP stdio channel. */
    const val NO_TTY = "-T"

    /** Inserts [NO_TTY] after the `ssh` executable and keeps the remote command as one last argv. */
    fun stdioConnection(connectionArgs: List<String>, remoteCommand: String): List<String> {
        require(connectionArgs.isNotEmpty()) { "SSH connection arguments must not be empty" }
        return buildList {
            add(connectionArgs.first())
            add(NO_TTY)
            addAll(connectionArgs.drop(1))
            add(remoteCommand)
        }
    }
}
