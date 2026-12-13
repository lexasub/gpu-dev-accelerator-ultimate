/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.load

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class PluginDirectoryTest {
    @TempDir
    lateinit var temp: Path

    @Test
    fun `resolves and reads an existing relative file`() {
        Files.writeString(temp.resolve("kernels.json"), "{}")

        val directory = PluginDirectory(temp)

        assertEquals(temp.toRealPath().resolve("kernels.json"), directory.resolve("kernels.json"))
        assertEquals("{}", directory.readText("kernels.json"))
    }

    @Test
    fun `resolves a nested directory and the file inside it`() {
        Files.createDirectory(temp.resolve("data"))
        Files.writeString(temp.resolve("data/kernels.json"), "{\"sources\":[]}")

        val directory = PluginDirectory(temp)

        assertEquals(temp.toRealPath().resolve("data"), directory.resolve("data"))
        assertEquals(temp.toRealPath().resolve("data/kernels.json"), directory.resolve("data/kernels.json"))
        assertEquals("{\"sources\":[]}", directory.readText("data/kernels.json"))
    }

    @Test
    fun `manifestPath points at plugin json`() {
        Files.writeString(temp.resolve("plugin.json"), "{}")

        val expected = temp.toRealPath().resolve("plugin.json")

        assertEquals(expected, PluginDirectory(temp).manifestPath())
    }

    @Test
    fun `returns null for a missing file`() {
        val directory = PluginDirectory(temp)

        assertNull(directory.resolve("kernels.json"))
        assertNull(directory.readText("kernels.json"))
    }

    @Test
    fun `returns null for blank and absolute input`() {
        val existing = Files.writeString(temp.resolve("kernels.json"), "{}")
        val directory = PluginDirectory(temp)

        assertNull(directory.resolve(""))
        assertNull(directory.resolve("   "))
        assertNull(directory.resolve(existing.toString()))
        assertNull(directory.readText(existing.toString()))
    }

    @Test
    fun `returns null for a dot dot escape even when the target exists`() {
        val sibling = temp.resolveSibling("plugin-escape-${temp.fileName}.txt")
        Files.writeString(sibling, "outside")
        try {
            val directory = PluginDirectory(temp)

            assertNull(directory.resolve("../" + sibling.fileName))
            assertNull(directory.resolve(".."))
            assertNull(directory.readText("../" + sibling.fileName))
        } finally {
            Files.deleteIfExists(sibling)
        }
    }

    @Test
    fun `returns nothing when the root does not exist`() {
        val directory = PluginDirectory(temp.resolve("absent"))

        assertNull(directory.resolve("plugin.json"))
        assertNull(directory.readText("plugin.json"))
    }

    @Test
    fun `rejects a symlink whose real target is outside the root`() {
        val root = Files.createDirectory(temp.resolve("plugin"))
        val secret = Files.writeString(temp.resolve("secret.txt"), "secret")
        val link = root.resolve("link.txt")
        assumeTrue(createSymlink(link, secret), "symbolic links are not supported here")

        val directory = PluginDirectory(root)

        assertNull(directory.resolve("link.txt"))
        assertNull(directory.readText("link.txt"))
    }

    @Test
    fun `accepts a symlink that stays inside the root`() {
        val target = Files.writeString(temp.resolve("kernels.json"), "{}")
        val link = temp.resolve("alias.json")
        assumeTrue(createSymlink(link, target), "symbolic links are not supported here")

        val directory = PluginDirectory(temp)

        assertEquals(target.toRealPath(), directory.resolve("alias.json"))
        assertEquals("{}", directory.readText("alias.json"))
    }

    private fun createSymlink(link: Path, target: Path): Boolean =
        runCatching { Files.createSymbolicLink(link, target) }.isSuccess
}
