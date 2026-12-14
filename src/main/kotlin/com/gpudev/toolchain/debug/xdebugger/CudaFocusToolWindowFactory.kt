/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.content.ContentFactory

/** Registers the native cuda-gdb MI panel as the `GPU CUDA Debug` tool window. */
class CudaFocusToolWindowFactory : ToolWindowFactory, DumbAware {

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val panel = CudaFocusPanel(project)
        val content = ContentFactory.getInstance().createContent(panel, "CUDA Focus", false)
        Disposer.register(content, panel)
        toolWindow.contentManager.addContent(content)
    }
}
