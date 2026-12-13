/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.hostkit.ui

import com.intellij.execution.filters.Filter
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * The filter is a pure string-to-range mapper on top of one platform lookup, so the filesystem is
 * mocked and the assertions stay on what the console actually gets: the highlighted range, the path
 * handed to the filesystem, and whether the mapper ran at all.
 */
class SourceLineFilterTest {

    private val project = mockk<Project>(relaxed = true)
    private val virtualFile = mockk<VirtualFile>()
    private val fileSystem = mockk<LocalFileSystem>()

    @BeforeEach
    fun setUp() {
        mockkStatic(LocalFileSystem::class)
        every { LocalFileSystem.getInstance() } returns fileSystem
        every { fileSystem.findFileByPath(any()) } returns virtualFile
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(LocalFileSystem::class)
    }

    private fun filter(mapper: (String) -> String? = { it }): SourceLineFilter =
        SourceLineFilter(project, mapper)

    private fun apply(line: String, underTest: SourceLineFilter = filter()): Filter.Result? =
        underTest.applyFilter(line, line.length)

    @Test
    fun `an nvcc style reference highlights the parenthesised location`() {
        val line = "/work/kernels/add.cu(42): error: identifier \"blockIdx\" is undefined"

        val result = apply(line)

        assertNotNull(result)
        assertEquals(0, result!!.highlightStartOffset)
        assertEquals("/work/kernels/add.cu(42)".length, result.highlightEndOffset)
        assertNotNull(result.hyperlinkInfo)
        verify(exactly = 1) { fileSystem.findFileByPath("/work/kernels/add.cu") }
    }

    @Test
    fun `a gcc style reference highlights the colon separated location`() {
        val line = "/work/kernels/add.cu:42: warning: unused variable 'idx'"

        val result = apply(line)

        assertNotNull(result)
        assertEquals(0, result!!.highlightStartOffset)
        assertEquals("/work/kernels/add.cu:42".length, result.highlightEndOffset)
        verify(exactly = 1) { fileSystem.findFileByPath("/work/kernels/add.cu") }
    }

    @Test
    fun `the mapper turns the printed path into the local one`() {
        val line = "/remote/wsl/kernels/add.cu:7: error: no matching function"
        var mapped: String? = null
        val result = apply(line, filter { printed -> mapped = printed; "/home/me/add.cu" })

        assertNotNull(result)
        assertEquals("/remote/wsl/kernels/add.cu", mapped)
        // The highlight follows the printed text, not the resolved path.
        assertEquals("/remote/wsl/kernels/add.cu:7".length, result!!.highlightEndOffset)
        verify(exactly = 1) { fileSystem.findFileByPath("/home/me/add.cu") }
    }

    @Test
    fun `a mapper returning null keeps the printed path`() {
        val line = "/remote/wsl/kernels/add.cu:7: error: no matching function"

        val result = apply(line, filter { null })

        assertNotNull(result)
        verify(exactly = 1) { fileSystem.findFileByPath("/remote/wsl/kernels/add.cu") }
    }

    @Test
    fun `a line without a source location is left alone`() {
        var mapperCalls = 0

        val result = apply("error: cannot find -lcuda", filter { mapperCalls++; null })

        assertNull(result)
        assertEquals(0, mapperCalls)
        verify(exactly = 0) { fileSystem.findFileByPath(any()) }
    }

    @Test
    fun `non source extensions and relative paths do not match`() {
        val underTest = filter { null }

        assertNull(apply("/work/notes.txt:12: warning: something", underTest))
        assertNull(apply("/work/build.log(7): error: nothing", underTest))
        assertNull(apply("kernels/add.cu:42: error: relative path", underTest))
        verify(exactly = 0) { fileSystem.findFileByPath(any()) }
    }
}
