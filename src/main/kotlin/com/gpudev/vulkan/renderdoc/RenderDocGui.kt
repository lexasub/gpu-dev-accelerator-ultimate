/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.vulkan.renderdoc

import com.intellij.execution.configurations.PathEnvironmentVariableUtil
import com.intellij.openapi.util.SystemInfo
import java.io.File

/** Locates the RenderDoc GUI used by the "Open in RenderDoc" action. */
internal object RenderDocGui {

    const val NAME = "renderdoc"

    /** Arch's package installs the Qt GUI as `qrenderdoc`; other packages use `renderdoc`. */
    private val NAMES = listOf("renderdoc", "qrenderdoc")

    /**
     * PATH first, then the sibling of the resolved `renderdoccmd`. The sibling fallback matters in
     * IDEs started from a desktop launcher, whose PATH is often narrower than the user's terminal.
     */
    fun resolve(toolPath: String?): String? {
        for (name in NAMES) {
            PathEnvironmentVariableUtil.findInPath(name)?.let { return it.absolutePath }
        }
        val tool = toolPath?.takeIf(String::isNotBlank)?.let(::File) ?: return null
        for (name in NAMES) {
            val executable = if (SystemInfo.isWindows) "$name.exe" else name
            val sibling = File(tool.parentFile, executable)
            if (sibling.canExecute()) return sibling.absolutePath
        }
        return null
    }
}
