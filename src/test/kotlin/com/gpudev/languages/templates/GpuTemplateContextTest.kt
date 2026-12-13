/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.languages.templates

import com.intellij.codeInsight.template.TemplateActionContext
import com.intellij.psi.PsiFile
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GpuTemplateContextTest {

    private val context = GpuTemplateContext()

    /**
     * Builds a real TemplateActionContext around a mocked file: the production code only reads
     * [com.intellij.psi.PsiFile.getName], so no live Project or Editor is needed.
     */
    private fun contextFor(fileName: String): TemplateActionContext {
        val file = mockk<PsiFile>(relaxed = true)
        every { file.name } returns fileName
        return TemplateActionContext.expanding(file, 0)
    }

    @Test
    fun `CUDA source and header files are template contexts`() {
        assertTrue(context.isInContext(contextFor("vectorAdd.cu")))
        assertTrue(context.isInContext(contextFor("kernels.cuh")))
    }

    @Test
    fun `Metal and OpenCL files are template contexts`() {
        assertTrue(context.isInContext(contextFor("shader.metal")))
        assertTrue(context.isInContext(contextFor("opencl_kernel.cl")))
    }

    @Test
    fun `unrelated file names are rejected`() {
        assertFalse(context.isInContext(contextFor("Main.kt")))
        assertFalse(context.isInContext(contextFor("kernel.cpp")))
        assertFalse(context.isInContext(contextFor("notes.txt")))
        assertFalse(context.isInContext(contextFor("Makefile")))
    }

    @Test
    fun `empty file name is not a template context`() {
        assertFalse(context.isInContext(contextFor("")))
    }

    @Test
    fun `matching is suffix based and case sensitive`() {
        assertFalse(context.isInContext(contextFor("kernel.cu.bak")))
        assertFalse(context.isInContext(contextFor("kernel.metal2")))
        assertFalse(context.isInContext(contextFor("KERNEL.CU")))
    }

    @Test
    fun `presentable name covers the gpu languages and inherited defaults are unset`() {
        assertEquals("GPU (CUDA/Metal/OpenCL)", context.presentableName)
        assertTrue(context.isExpandableFromEditor)
        assertNull(context.createHighlighter())
    }
}
