/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.settings

import com.intellij.openapi.application.ApplicationManager
import com.intellij.util.messages.Topic

fun interface GpuToolchainChangedListener {
    fun toolchainChanged()
}

/** Application-wide notification so every open project can refresh its toolchain UI. */
object GpuToolchainTopics {

    val PROFILE_CHANGED: Topic<GpuToolchainChangedListener> =
        Topic.create("GPU Dev toolchain profile changed", GpuToolchainChangedListener::class.java)

    fun notifyChanged() {
        runCatching {
            ApplicationManager.getApplication()
                ?.messageBus
                ?.syncPublisher(PROFILE_CHANGED)
                ?.toolchainChanged()
        }
    }
}
