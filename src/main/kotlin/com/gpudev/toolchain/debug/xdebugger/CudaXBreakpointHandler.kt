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
 * the debug process does not grow a breakpoint API of its own. Status reporting is injected as
 * callbacks so the handler stays unit-testable without an XDebugSession.
 */
internal class CudaXBreakpointHandler(
    private val send: (String) -> Unit,
    private val registry: CudaBreakpointRegistry,
    private val toDebuggerPath: (String) -> String,
    private val verify: (XLineBreakpoint<*>) -> Unit = {},
    private val invalidate: (XLineBreakpoint<*>, String) -> Unit = { _, _ -> }
) : XBreakpointHandler<XLineBreakpoint<CudaBreakpointProperties>>(CudaLineBreakpointType::class.java) {

    private val breakpointsBySite = mutableMapOf<CudaBreakpointSite, XLineBreakpoint<CudaBreakpointProperties>>()

    override fun registerBreakpoint(breakpoint: XLineBreakpoint<CudaBreakpointProperties>) {
        val site = siteOf(breakpoint)
        synchronized(breakpointsBySite) { breakpointsBySite[site] = breakpoint }
        registry.expect(site)
        send(CudaBreakpointCommands.insert(site))
    }

    override fun unregisterBreakpoint(breakpoint: XLineBreakpoint<CudaBreakpointProperties>, temporary: Boolean) {
        val site = siteOf(breakpoint)
        val number = registry.numberFor(site)
        registry.forget(site)
        synchronized(breakpointsBySite) { breakpointsBySite.remove(site) }
        if (number != null && !temporary) send(CudaBreakpointCommands.delete(number))
    }

    fun markVerified(site: CudaBreakpointSite?) {
        val breakpoint = site?.let { synchronized(breakpointsBySite) { breakpointsBySite[it] } } ?: return
        verify(breakpoint)
    }

    fun markInvalid(site: CudaBreakpointSite?, message: String) {
        val breakpoint = site?.let { synchronized(breakpointsBySite) { breakpointsBySite[it] } } ?: return
        invalidate(breakpoint, message)
    }

    private fun siteOf(breakpoint: XLineBreakpoint<CudaBreakpointProperties>): CudaBreakpointSite {
        val localPath = breakpoint.fileUrl.substringAfter("file://", breakpoint.fileUrl)
        return CudaBreakpointCommands.site(toDebuggerPath(localPath), breakpoint.line)
    }
}
