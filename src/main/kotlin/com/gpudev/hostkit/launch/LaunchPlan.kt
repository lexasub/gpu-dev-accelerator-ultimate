/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.hostkit.launch

import com.gpudev.hostkit.remote.RemoteTarget
import com.gpudev.hostkit.remote.SshCommandLine
import java.io.File

/**
 * One resolved launch: the local argv to start, its local working directory and how the command
 * looks on the machine that runs it.
 *
 * [overSsh] is the single owner of the "wrap argv into ssh" shape (`ssh <options> -tt <target>
 * '<remote command>'`, with the remote `cd`/environment prefix), so every backend that launches
 * something over SSH — a debugger, a profiler, a compiler — produces the same line and the same
 * quoting instead of re-deriving it.
 *
 * [workDirectory] is `null` for remote plans because the directory change travels inside the ssh
 * command; the local PTY/process must not try to `cd` into a remote path.
 */
internal data class LaunchPlan(
    val command: List<String>,
    val workDirectory: File?,
    /** The command as the target machine sees it; equals the local argv for [local] plans. */
    val display: String
) {

    companion object {
        /** A plain local launch: [command] runs on this machine in [workDirectory]. */
        fun local(command: List<String>, workDirectory: File?): LaunchPlan =
            LaunchPlan(command, workDirectory, SshCommandLine.line(command))

        /**
         * An interactive launch on [target]: a remote pseudo-terminal is requested because the
         * payload (a debugger, a shell) expects a tty, and the working directory is applied inside
         * the remote command rather than by the local process.
         */
        fun overSsh(
            target: RemoteTarget,
            command: List<String>,
            workingDirectory: String?,
            sshExecutable: String = DEFAULT_SSH_EXECUTABLE
        ): LaunchPlan {
            val directory = SshCommandLine.workDirectory(workingDirectory, target.workingRoot)
            val remoteCommand = SshCommandLine.remoteCommand(command, directory)
            val connection = SshCommandLine.connectionArgs(target, sshExecutable)
            // Options must precede the destination; `-tt` belongs with them, not with the payload.
            val argv = connection.take(1) + INTERACTIVE_TTY + connection.drop(1) + remoteCommand
            return LaunchPlan(argv, workDirectory = null, display = remoteCommand)
        }

        private const val DEFAULT_SSH_EXECUTABLE = "ssh"
        private const val INTERACTIVE_TTY = "-tt"
    }
}
