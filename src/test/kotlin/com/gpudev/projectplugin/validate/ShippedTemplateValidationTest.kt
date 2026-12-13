/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.validate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Runs [PluginValidator] against the template that ships in the plugin zip.
 *
 * The template is the documentation's executable example, so it must validate unchanged. The
 * directory is copied to `@TempDir` first: the validator is read-only, but a copy keeps the
 * repository untouched even if a future check grows a write.
 */
class ShippedTemplateValidationTest {

    @Test
    fun `the shipped template validates without errors`(@TempDir tempDir: Path) {
        val source = locateTemplate()
        val copy = copyTemplate(source, tempDir.resolve("project-plugin-template"))
        val report = PluginValidator().validate(copy)
        assertEquals(
            0,
            report.errors.size,
            "the shipped template must validate unchanged, but got: " +
                report.errors.joinToString(separator = "; ") { it.toString() }
        )
        assertTrue(report.isValid, "template validation reported errors")
    }

    private fun copyTemplate(source: Path, target: Path): Path {
        Files.createDirectories(target)
        Files.walk(source).use { paths ->
            for (path in paths) {
                val destination = target.resolve(source.relativize(path).toString())
                if (Files.isDirectory(path)) {
                    Files.createDirectories(destination)
                } else {
                    Files.createDirectories(destination.parent)
                    Files.copy(path, destination, StandardCopyOption.REPLACE_EXISTING)
                }
            }
        }
        return target
    }

    /**
     * Prefers the packaged resource, so the test also proves the template is on the classpath, and
     * falls back to the source tree when the test runs without `processResources`.
     */
    private fun locateTemplate(): Path {
        val resource = requireNotNull(javaClass.getResource("/$TEMPLATE_ROOT/plugin.json")) {
            "the packaged template resource /$TEMPLATE_ROOT/plugin.json is missing"
        }
        val packaged = runCatching { Path.of(resource.toURI()) }.getOrNull()
        val source = packaged?.parent ?: Path.of("src/main/resources/$TEMPLATE_ROOT")
        assertTrue(Files.isDirectory(source), "template directory not found at $source")
        return source
    }

    private companion object {
        const val TEMPLATE_ROOT = "project-plugin-template"
    }
}
