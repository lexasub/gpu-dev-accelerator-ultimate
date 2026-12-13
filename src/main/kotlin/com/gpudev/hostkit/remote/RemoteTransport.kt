/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.hostkit.remote

/**
 * How one machine and filesystem executes argv: paths, temporary artifacts, transfers and output.
 *
 * The interface is deliberately free of tool provenance and settings: resolving *which* tool to run
 * (and why that path was chosen) is the caller's business, so a second backend can implement this
 * without inheriting the first one's policy. [RemoteToolTransport] adds that resolution layer.
 */
internal interface RemoteTransport {
    /** Default keeps every existing transport on the historical transfer path. */
    val tempArtifactPolicy: TempArtifactPolicy get() = TempArtifactPolicy.TRANSFER

    fun resolve(configuredPath: String, vararg names: String): String?

    fun run(
        command: List<String>,
        workDirectory: String?,
        timeoutMs: Int,
        environment: List<String> = emptyList()
    ): ToolResult

    fun toRemotePath(localPath: String): String
    fun toLocalPath(remotePath: String): String?
    fun createTemporaryFile(): String
    fun needsTransfer(localPath: String, remotePath: String): Boolean
    fun upload(localPath: String, remotePath: String)
    fun download(remotePath: String, localPath: String)
    fun delete(remotePath: String, timeoutMs: Int)

    /**
     * The exact command line for one [run], rendered for the machine that executes it. Transports
     * that cannot state it truthfully keep the `null` default instead of inventing a line.
     */
    fun describe(
        command: List<String>,
        workDirectory: String?,
        environment: List<String> = emptyList()
    ): ExecutedCommandLine? = null
}
