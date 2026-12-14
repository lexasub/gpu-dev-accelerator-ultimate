/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class CudaBreakpointRegistryTest {

    private val first = CudaBreakpointSite("/ws/add.cu", 12)
    private val second = CudaBreakpointSite("/ws/add.cu", 30)

    private fun reply(number: Int) = "bkpt={number=\"$number\",type=\"breakpoint\"}"

    @Test
    fun `an insert reply gives its site the number cuda-gdb chose`() {
        val registry = CudaBreakpointRegistry()

        registry.expect(first)
        val accepted = registry.acceptResponse(reply(1))

        assertEquals(first, accepted)
        assertEquals(1L, registry.numberFor(first))
    }

    @Test
    fun `replies are matched to inserts in send order`() {
        val registry = CudaBreakpointRegistry()

        registry.expect(first)
        registry.expect(second)

        assertEquals(first, registry.acceptResponse(reply(5)))
        assertEquals(second, registry.acceptResponse(reply(6)))

        assertEquals(5L, registry.numberFor(first))
        assertEquals(6L, registry.numberFor(second))
    }

    @Test
    fun `a rejected insert does not shift the following one`() {
        val registry = CudaBreakpointRegistry()

        registry.expect(first)
        registry.expect(second)

        assertEquals(first, registry.rejectResponse())
        val accepted = registry.acceptResponse(reply(9))

        assertEquals(second, accepted)
        assertNull(registry.numberFor(first))
        assertEquals(9L, registry.numberFor(second))
    }

    @Test
    fun `a reply that carries no breakpoint leaves the queue untouched`() {
        val registry = CudaBreakpointRegistry()

        registry.expect(first)
        assertNull(registry.acceptResponse("stopped-threads=\"all\""))
        assertEquals(first, registry.acceptResponse(reply(3)))

        assertEquals(3L, registry.numberFor(first))
    }

    @Test
    fun `forgetting a site drops its number and any pending insert`() {
        val registry = CudaBreakpointRegistry()

        registry.expect(first)
        registry.acceptResponse(reply(1))
        registry.forget(first)

        assertNull(registry.numberFor(first))
        // The forgotten site is no longer waiting, so the next reply belongs to the next insert.
        registry.expect(second)
        assertEquals(second, registry.acceptResponse(reply(2)))
        assertEquals(2L, registry.numberFor(second))
    }

    @Test
    fun `forgetting a pending insert stops it from claiming the next reply`() {
        val registry = CudaBreakpointRegistry()

        registry.expect(first)
        registry.forget(first)

        registry.expect(second)
        assertEquals(second, registry.acceptResponse(reply(7)))
        assertNull(registry.numberFor(first))
        assertEquals(7L, registry.numberFor(second))
    }

    @Test
    fun `reject with no pending insert returns null`() {
        val registry = CudaBreakpointRegistry()

        assertNull(registry.rejectResponse())
    }
}
