/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.hostkit.profile

import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Filesystem naming shared by tools that write one directory per run.
 *
 * A profiler, a trace collector or a benchmark produces `<root>/<timestamp>-<tool>/`; the timestamp
 * format and the collision handling are the same everywhere, so they live here instead of being
 * copied per domain. The domain still owns the root and the tool name.
 */
internal object RunOutputLayout {

    private val TIMESTAMP_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

    fun timestamp(now: LocalDateTime): String = now.format(TIMESTAMP_FORMAT)

    /**
     * Adds a numeric suffix when two runs start within the same second (the timestamp format is
     * second-resolution). Never returns a path that [exists] reports as taken.
     */
    fun uniqueDirectory(base: File, exists: (File) -> Boolean = File::exists): File {
        if (!exists(base)) return base
        val parent = base.parentFile ?: return base
        var suffix = 2
        while (true) {
            val candidate = File(parent, "${base.name}-$suffix")
            if (!exists(candidate)) return candidate
            suffix++
        }
    }
}
