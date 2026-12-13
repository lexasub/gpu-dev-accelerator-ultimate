/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import com.intellij.xdebugger.breakpoints.XBreakpointHandler
import com.intellij.xdebugger.breakpoints.XLineBreakpoint

/**
 * Bridges platform line breakpoints to cuda-gdb `-break-insert`/`-break-delete`.
 *
 * The platform calls [registerBreakpoint] for every existing breakpoint once the process can accept
 * breakpoints, and for each new one afterwards, so nothing is replayed by hand. Paths are translated
 * by `toDebuggerPath`: under the plugin SSH backend the debugger sees the remote tree, not the IDE
 * one, and a breakpoint in the wrong path would stay pending forever.
 *
 * The handler owns the MI number bookkeeping ([registry]) and only needs a way to send commands, so
 * the debug process does not grow a breakpoint API of its own.
 */
internal class CudaXBreakpointHandler(
    private val send: (String) -> Unit,
    private val registry: CudaBreakpointRegistry,
    private val toDebuggerPath: (String) -> String
) : XBreakpointHandler<XLineBreakpoint<CudaBreakpointProperties>>(CudaLineBreakpointType::class.java) {

    override fun registerBreakpoint(breakpoint: XLineBreakpoint<CudaBreakpointProperties>) {
        val site = siteOf(breakpoint)
        registry.expect(site)
        send(CudaBreakpointCommands.insert(site))
    }

    override fun unregisterBreakpoint(breakpoint: XLineBreakpoint<CudaBreakpointProperties>, temporary: Boolean) {
        val site = siteOf(breakpoint)
        val number = registry.numberFor(site)
        registry.forget(site)
        if (number != null && !temporary) send(CudaBreakpointCommands.delete(number))
    }

    private fun siteOf(breakpoint: XLineBreakpoint<CudaBreakpointProperties>): CudaBreakpointSite {
        val localPath = breakpoint.fileUrl.substringAfter("file://", breakpoint.fileUrl)
        return CudaBreakpointCommands.site(toDebuggerPath(localPath), breakpoint.line)
    }
}
