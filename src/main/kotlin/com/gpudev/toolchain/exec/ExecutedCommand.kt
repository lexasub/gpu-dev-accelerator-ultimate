/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

import com.intellij.openapi.util.SystemInfo
import com.gpudev.toolchain.ssh.SshCommandLine

/** The shell a locally executed command line will be pasted back into. */
internal enum class CommandShell { POSIX, WINDOWS }

/** The local platform's shell; unit tests pass [CommandShell] explicitly instead. */
internal object HostShell {
    val current: CommandShell
        get() = if (SystemInfo.isWindows) CommandShell.WINDOWS else CommandShell.POSIX
}

/** Where a command actually ran, which decides what its rendered line means. */
enum class CommandOrigin(val label: String) {
    /** A process started directly on this machine. */
    LOCAL("local"),

    /** CLion's own remote toolchain; the line is the shell command on the remote host. */
    CLION_SSH("CLion SSH remote"),

    /** The plugin-owned SSH transport; the line is the local `ssh ...` invocation. */
    PLUGIN_SSH("plugin SSH remote")
}

/**
 * A command line exactly as it was executed, ready to paste into a terminal.
 *
 * [text] is already redacted (see [CommandRedaction]) and already carries the working directory
 * used by the run, so copying it is enough to reproduce the invocation:
 * - local: `cd '<dir>' && <program> <args>` rendered for this platform's shell;
 * - plugin SSH: the complete local `ssh <options> <target> '<remote command>'` invocation;
 * - CLion SSH: the remote shell command (`cd '<dir>' && exec ...`) run on the CLion host.
 */
data class ExecutedCommandLine(
    val text: String,
    val origin: CommandOrigin,
    /** Directory the command ran in, on the machine that ran it. */
    val workDir: String? = null
) {
    init {
        require(text.isNotBlank()) { "Executed command line must not be blank" }
    }
}

/**
 * Shell-safe rendering of an argument vector.
 *
 * POSIX quoting is delegated to [SshCommandLine.quote] so the console copy form, the remote
 * transport and the ssh command builder share one set of rules. Windows quoting targets `cmd.exe`
 * and only quotes when the argument needs it; `%VAR%` expansion cannot be escaped by quoting and
 * is deliberately left alone rather than mangled.
 */
internal object ShellCommandLine {

    private val WINDOWS_SAFE = Regex("[A-Za-z0-9_@+=:,./\\\\-]+")

    /** Joins [argv] into one paste-able line; empty argv is rejected. */
    fun join(argv: List<String>, shell: CommandShell): String {
        require(argv.isNotEmpty()) { "Command must not be empty" }
        return argv.joinToString(" ") { quote(it, shell) }
    }

    fun quote(argument: String, shell: CommandShell): String = when (shell) {
        CommandShell.POSIX -> SshCommandLine.quote(argument)
        CommandShell.WINDOWS -> windowsQuote(argument)
    }

    /** Prefixes a `cd` for [directory]; Windows needs `/d` to cross drive letters. */
    fun changeDirectory(directory: String, shell: CommandShell): String = when (shell) {
        CommandShell.POSIX -> "cd ${quote(directory, shell)}"
        CommandShell.WINDOWS -> "cd /d ${quote(directory, shell)}"
    }

    /**
     * Quotes for a full line: `cd <dir> && <argv>`; empty argv is rejected.
     *
     * [environment] is applied to the executed command, not to the `cd`: inline POSIX assignments
     * go immediately before the program, and Windows uses `set "KEY=value" &&` prefixes.
     */
    fun line(
        argv: List<String>,
        workDir: String?,
        shell: CommandShell,
        environment: List<String> = emptyList()
    ): String {
        val command = join(argv, shell)
        return if (shell == CommandShell.POSIX) {
            val assignments = EnvironmentVariables.assignments(environment) { quote(it, shell) }
            val withEnvironment = if (assignments.isEmpty()) command else "$assignments $command"
            if (workDir.isNullOrBlank()) withEnvironment else "${changeDirectory(workDir, shell)} && $withEnvironment"
        } else {
            val parts = mutableListOf<String>()
            EnvironmentVariables.windowsSetCommands(environment).takeIf { it.isNotEmpty() }?.let(parts::add)
            if (!workDir.isNullOrBlank()) parts += changeDirectory(workDir, shell)
            parts += command
            parts.joinToString(" && ")
        }
    }

    private fun windowsQuote(argument: String): String {
        if (argument.isNotEmpty() && WINDOWS_SAFE.matches(argument)) return argument
        return "\"" + argument.replace("\"", "\"\"") + "\""
    }
}

/**
 * Masks credentials in command lines. The rule is intentionally narrow and predictable:
 *
 * 1. An argument of the form `NAME=VALUE` (environment assignment or `--flag=value`) is masked
 *    when `NAME` contains a secret word (`token`, `password`, `secret`, `credential`, ...) or is
 *    an `api`/`access`/`private`/`auth`/`secret` + `key` pair.
 * 2. A bare secret flag such as `--token` with no `=` masks the following argument.
 * 3. Everything else passes through untouched, including filenames like `TOKENIZER=bert`.
 *
 * The masked value becomes [MASK]. Masking is applied before shell quoting, so the copied line is
 * still syntactically valid.
 */
internal object CommandRedaction {

    const val MASK = "***"

    private val SECRET_WORDS = setOf("token", "password", "passwd", "secret", "credential", "apikey")
    private val KEY_QUALIFIERS = setOf("api", "access", "private", "auth", "secret")

    fun redactArgument(argument: String): String {
        val equals = argument.indexOf('=')
        if (equals <= 0) return argument
        val name = argument.substring(0, equals)
        return if (isSecretName(name)) name + "=" + MASK else argument
    }

    /** Masks each argument, carrying a bare secret flag over to the value that follows it. */
    fun redactAll(argv: List<String>): List<String> {
        val redacted = ArrayList<String>(argv.size)
        var maskNext = false
        for (token in argv) {
            if (maskNext) {
                redacted.add(MASK)
                maskNext = false
                continue
            }
            redacted.add(redactArgument(token))
            maskNext = token.length > 1 &&
                token.startsWith("-") &&
                !token.contains('=') &&
                isSecretName(token)
        }
        return redacted
    }

    fun isSecretName(name: String): Boolean {
        val words = name.lowercase()
            .trimStart('-')
            .split(Regex("[^a-z0-9]+"))
            .filter(String::isNotEmpty)
        if (words.any { it in SECRET_WORDS }) return true
        return "key" in words && words.any { it in KEY_QUALIFIERS }
    }
}

/**
 * One executed tool command, as kept by [GpuCommandHistoryService].
 *
 * [commandLine] is already redacted; [toolName] is the action or program that ran it.
 */
internal data class ExecutedCommand(
    val toolName: String,
    val commandLine: ExecutedCommandLine,
    val exitCode: Int,
    val timestampMs: Long
) {
    val command: String get() = commandLine.text
    val origin: CommandOrigin get() = commandLine.origin
    val workDir: String? get() = commandLine.workDir

    /** Text for "Copy Command": the exact line plus a trailing newline for a terminal paste. */
    fun clipboardText(): String = commandLine.text + "\n"

    /** Console echo prefix; remote origins are labelled so the line is not mistaken for a local run. */
    fun consoleLabel(): String =
        if (origin == CommandOrigin.LOCAL) "Command: " else "Command (${origin.label}): "
}

/** A bounded, thread-safe ring of the most recent executed commands (oldest first). */
internal class CommandHistory(private val limit: Int = DEFAULT_LIMIT) {

    init {
        require(limit > 0) { "History limit must be positive: $limit" }
    }

    private val entries = ArrayDeque<ExecutedCommand>()

    fun record(command: ExecutedCommand) {
        synchronized(entries) {
            entries.addLast(command)
            while (entries.size > limit) entries.removeFirst()
        }
    }

    fun last(): ExecutedCommand? = synchronized(entries) { entries.lastOrNull() }

    fun snapshot(): List<ExecutedCommand> = synchronized(entries) { entries.toList() }

    fun size(): Int = synchronized(entries) { entries.size }

    fun clear() {
        synchronized(entries) { entries.clear() }
    }

    companion object {
        const val DEFAULT_LIMIT = 20
    }
}
