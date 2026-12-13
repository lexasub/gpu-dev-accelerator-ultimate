/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.hostkit.remote

/**
 * Everything one non-interactive SSH connection needs, without any settings or IDE types.
 *
 * A host application converts its own persisted profile into this value; that keeps the transport
 * reusable for another toolchain (a different language, framework or remote backend) and lets
 * [PluginSshSharedFsTransport] and [SshCommandLine] stay free of application state.
 */
internal data class RemoteTarget(
    val host: String = "",
    val port: Int = 22,
    val user: String = "",
    /**
     * Working root for commands that do not set their own directory. A per-command directory always
     * wins; blank keeps the ssh login directory.
     */
    val workingRoot: String = "",
    val identityFile: String = "",
    val extraOptions: String = "",
    val connectTimeoutSeconds: Int = 10
)
