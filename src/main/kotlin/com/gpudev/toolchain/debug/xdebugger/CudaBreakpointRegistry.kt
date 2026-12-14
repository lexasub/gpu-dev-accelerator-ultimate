/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

/**
 * Correlates `-break-insert` requests with the numbers cuda-gdb assigns.
 *
 * MI replies arrive asynchronously and do not echo the location, while a delete needs the number.
 * Inserts are therefore remembered in send order, and the next `bkpt={number=…}` reply is attached
 * to the oldest waiting site. A rejected insert drops its site instead of shifting the queue.
 *
 * Pure and self-synchronized: the session sends from its command queue, the XDebugger handler may
 * register from the EDT, and both touch this object.
 */
internal class CudaBreakpointRegistry {

    private val pending = ArrayDeque<CudaBreakpointSite>()
    private val numbers = HashMap<CudaBreakpointSite, Long>()

    /** Remembers that an insert for [site] was sent and awaits its number. */
    @Synchronized
    fun expect(site: CudaBreakpointSite) {
        pending.addLast(site)
    }

    /** Attaches the number from a `^done` body to the oldest waiting site and returns it. */
    @Synchronized
    fun acceptResponse(body: String): CudaBreakpointSite? {
        val number = CudaBreakpointCommands.breakpointNumber(body) ?: return null
        val site = pending.removeFirstOrNull() ?: return null
        numbers[site] = number
        return site
    }

    /** Drops the oldest waiting site when cuda-gdb rejected its insert and returns it. */
    @Synchronized
    fun rejectResponse(): CudaBreakpointSite? {
        return pending.removeFirstOrNull()
    }

    @Synchronized
    fun numberFor(site: CudaBreakpointSite): Long? = numbers[site]

    /** Forgets a site whose breakpoint was removed or could never be installed. */
    @Synchronized
    fun forget(site: CudaBreakpointSite) {
        pending.remove(site)
        numbers.remove(site)
    }
}
