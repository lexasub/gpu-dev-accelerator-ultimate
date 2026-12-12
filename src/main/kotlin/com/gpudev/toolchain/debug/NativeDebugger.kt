/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug

import com.intellij.execution.configurations.PathEnvironmentVariableUtil
import com.intellij.openapi.util.SystemInfo
import java.io.File

/** CPU-side debugger used for native/Vulkan application launch (NVIDIA/AMD-neutral). */
enum class NativeDebuggerKind(val displayName: String, val executableName: String) {
    GDB("gdb", "gdb"),
    LLDB("lldb", "lldb");

    companion object {
        /** Default preference: gdb on Linux/Windows, lldb on macOS (both remain selectable). */
        fun preferred(): NativeDebuggerKind = if (SystemInfo.isMac) LLDB else GDB

        fun fromName(name: String?): NativeDebuggerKind? =
            values().firstOrNull { it.name.equals(name?.trim(), ignoreCase = true) }
    }
}

/** Resolves a native debugger executable on the local machine. */
object NativeDebuggerResolver {

    /**
     * Resolves [kind] to an executable path/name.
     *
     * [configuredPath] wins when non-blank (explicit user choice). Otherwise the debugger is looked
     * up on PATH. Returns the configured value even if it is not found on PATH so a remote/shared-FS
     * command name like `gdb` can still be passed through.
     */
    fun resolve(configuredPath: String?, kind: NativeDebuggerKind): String {
        val explicit = configuredPath?.trim().orEmpty()
        if (explicit.isNotEmpty()) return explicit
        return PathEnvironmentVariableUtil.findInPath(kind.executableName)?.absolutePath ?: kind.executableName
    }

    /** Best-effort local availability check (PATH or explicit file). */
    fun isAvailable(configuredPath: String?, kind: NativeDebuggerKind): Boolean {
        val explicit = configuredPath?.trim().orEmpty()
        if (explicit.isNotEmpty()) {
            val file = File(explicit)
            return if (file.isAbsolute || explicit.contains('/') || explicit.contains('\\')) file.canExecute()
            else PathEnvironmentVariableUtil.findInPath(explicit) != null
        }
        return PathEnvironmentVariableUtil.findInPath(kind.executableName) != null
    }
}
