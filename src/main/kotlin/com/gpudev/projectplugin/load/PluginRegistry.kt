/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.load

import com.gpudev.projectplugin.manifest.PluginManifest
import com.gpudev.projectplugin.validate.ValidationReport
import java.nio.file.Path
import java.util.LinkedHashMap
import java.util.LinkedHashSet

/**
 * What the project knows about one plugin directory: where it lives, the parsed manifest (if any)
 * and the validation result that gates whether it may run.
 */
data class PluginStatus(
    val dir: Path,
    val manifest: PluginManifest?,
    val report: ValidationReport
) {
    /** A plugin is usable only when its manifest parsed and validation found no error. */
    val loaded: Boolean
        get() = report.isValid && manifest != null
}

/**
 * In-memory set of plugins attached to a project, keyed by the user-visible plugin key.
 *
 * No IDE services and no background work: every operation is a short synchronized block, so a
 * status is either fully attached or fully absent.
 */
class PluginRegistry {
    private val entries = LinkedHashMap<String, PluginStatus>()

    /** Inserts [status] under [key], replacing any previous entry for that key. */
    fun attach(key: String, status: PluginStatus) {
        synchronized(entries) { entries[key] = status }
    }

    /** Removes [key] if present; removing an unknown key is a no-op. */
    fun detach(key: String) {
        synchronized(entries) { entries.remove(key) }
    }

    /** Current status for [key], or `null` when no such plugin is attached. */
    fun status(key: String): PluginStatus? = synchronized(entries) { entries[key] }

    /** Snapshot of the attached keys; later [attach]/[detach] calls do not modify it. */
    fun keys(): Set<String> = synchronized(entries) { LinkedHashSet(entries.keys) }

    /** Detaches every plugin. */
    fun clear() {
        synchronized(entries) { entries.clear() }
    }
}
