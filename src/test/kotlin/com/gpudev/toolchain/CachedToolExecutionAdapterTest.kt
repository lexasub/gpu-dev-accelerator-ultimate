/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import com.gpudev.toolchain.CachedToolExecutionAdapter
import com.gpudev.toolchain.exec.ToolExecutionAdapter
import com.gpudev.toolchain.exec.ToolInvocation
import com.gpudev.toolchain.exec.ToolResult

class CachedToolExecutionAdapterTest {

    @Test
    fun `builds the project adapter once and reuses it across caches`() {
        val project = projectWithUserData()
        var builds = 0
        val remote = FakeAdapter()

        assertSame(remote, CachedToolExecutionAdapter(project, "profile-a") { builds++; remote }.get())
        assertSame(remote, CachedToolExecutionAdapter(project, "profile-a") { builds++; FakeAdapter() }.get())
        assertEquals(1, builds)
    }

    @Test
    fun `rebuilds the adapter when the settings fingerprint changes`() {
        val project = projectWithUserData()
        var builds = 0
        val first = FakeAdapter()
        val second = FakeAdapter()

        assertSame(first, CachedToolExecutionAdapter(project, "profile-a") { builds++; first }.get())
        assertSame(second, CachedToolExecutionAdapter(project, "profile-b") { builds++; second }.get())
        assertSame(second, CachedToolExecutionAdapter(project, "profile-b") { builds++; first }.get())
        assertEquals(2, builds)
    }

    @Test
    fun `keeps distinct projects independent`() {
        val first = FakeAdapter()
        val second = FakeAdapter()

        assertSame(first, CachedToolExecutionAdapter(projectWithUserData(), "same") { first }.get())
        assertSame(second, CachedToolExecutionAdapter(projectWithUserData(), "same") { second }.get())
    }

    private fun projectWithUserData(): Project {
        val store = mutableMapOf<Key<*>, Any?>()
        val project = mockk<Project>(relaxed = true)
        every { project.getUserData(any<Key<Any>>()) } answers {
            store[firstArg<Key<*>>()]
        }
        every { project.putUserData(any<Key<Any>>(), any()) } answers {
            store[firstArg<Key<*>>()] = secondArg<Any?>()
        }
        return project
    }

    private class FakeAdapter : ToolExecutionAdapter {
        override fun resolve(configuredPath: String, vararg names: String): String? = null
        override fun execute(invocation: ToolInvocation, timeoutMs: Int, transferFiles: Boolean): ToolResult =
            ToolResult(0, "", "", false)
        override fun localPath(toolchainPath: String): String = toolchainPath
    }
}
