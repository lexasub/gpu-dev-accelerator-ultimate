/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.load

import com.gpudev.projectplugin.manifest.ManifestParseResult
import com.gpudev.projectplugin.manifest.ManifestParser
import com.gpudev.projectplugin.settings.ProjectPluginSettings
import com.gpudev.projectplugin.validate.PluginValidator
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Pure load/attach logic for a project plugin.
 *
 * Kept free of IntelliJ [Project] fixtures so tests can exercise real manifest parsing and
 * validation against temp directories. [ProjectPluginService] delegates to it.
 */
class ProjectPluginLoader(
    private val validator: PluginValidator = PluginValidator(),
    private val manifestParser: ManifestParser = ManifestParser(),
    private val registry: PluginRegistry = PluginRegistry()
) {

    private val lock = Any()

    internal fun <T> locked(block: () -> T): T = synchronized(lock) { block() }

    fun status(pluginDir: String?): PluginStatus? =
        locked { key(pluginDir)?.let { registry.status(it) } }

    fun pluginDir(pluginDir: String?): Path? =
        locked { key(pluginDir)?.let { key -> runCatching { Path.of(key) }.getOrNull() } }

    fun attach(state: ProjectPluginSettings.State, dir: Path): PluginStatus {
        val normalized = normalize(dir)
        return locked {
            val status = load(normalized)
            val newKey = normalized.toString()
            val previousKey = key(state.pluginDir)?.takeIf { it != newKey }
            registry.attach(newKey, status)
            if (previousKey != null) registry.detach(previousKey)
            state.pluginDir = newKey
            status
        }
    }

    fun detach(state: ProjectPluginSettings.State) {
        locked {
            key(state.pluginDir)?.let { registry.detach(it) }
            state.pluginDir = null
        }
    }

    fun reload(state: ProjectPluginSettings.State): PluginStatus? = locked {
        val dir = pluginDir(state.pluginDir) ?: return@locked null
        val status = load(dir)
        registry.attach(dir.toString(), status)
        status
    }

    internal fun load(dir: Path): PluginStatus {
        val normalized = normalize(dir)
        val report = validator.validate(normalized)
        val manifestPath = PluginDirectory(normalized).manifestPath()
        val manifest = if (manifestPath == null) {
            null
        } else {
            when (val result = manifestParser.parseFile(manifestPath)) {
                is ManifestParseResult.Ok -> result.manifest
                is ManifestParseResult.Failed -> null
            }
        }
        return PluginStatus(normalized, manifest, report)
    }

    private fun key(pluginDir: String?): String? {
        val raw = pluginDir?.takeIf { it.isNotBlank() } ?: return null
        val path = runCatching { Path.of(raw) }.getOrNull() ?: return null
        return normalize(path).toString()
    }

    private fun normalize(dir: Path): Path = dir.toAbsolutePath().normalize()
}

/**
 * Project-level owner of the attached plugin. Persists the plugin directory in
 * [ProjectPluginSettings] and keeps the loaded [PluginStatus] in a [PluginRegistry].
 */
@Service(Service.Level.PROJECT)
class ProjectPluginService(private val project: Project) {

    private val loader = ProjectPluginLoader()
    private val changeListeners = CopyOnWriteArrayList<() -> Unit>()

    fun status(): PluginStatus? = loader.locked { loader.status(settings().pluginDir) }

    fun pluginDir(): Path? = loader.locked { loader.pluginDir(settings().pluginDir) }

    /** Registers [listener] for completed plugin changes; called on the thread that changed it. */
    fun addChangeListener(disposable: Disposable, listener: () -> Unit) {
        changeListeners += listener
        Disposer.register(disposable, Disposable { changeListeners.remove(listener) })
    }

    fun attach(dir: Path): PluginStatus {
        val status = loader.locked { loader.attach(settings(), dir) }
        notifyChanged()
        return status
    }

    fun detach() {
        loader.locked { loader.detach(settings()) }
        notifyChanged()
    }

    fun reload(): PluginStatus? {
        val status = loader.locked { loader.reload(settings()) }
        notifyChanged()
        return status
    }

    fun logFile(): Path? = runCatching {
        settings().logFile?.takeIf { it.isNotBlank() }?.let(Path::of)
    }.getOrNull()

    fun setLogFile(path: Path?) {
        settings().logFile = path?.toAbsolutePath()?.normalize()?.toString()
    }

    private fun settings(): ProjectPluginSettings.State = ProjectPluginSettings.getInstance(project).state

    private fun notifyChanged() {
        changeListeners.forEach { listener -> runCatching { listener() } }
    }

    companion object {
        fun getInstance(project: Project): ProjectPluginService =
            project.getService(ProjectPluginService::class.java)
    }
}
