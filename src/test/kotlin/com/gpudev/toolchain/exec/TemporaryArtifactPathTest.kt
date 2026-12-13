/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

import com.gpudev.hostkit.remote.IdentityPathMapper
import com.gpudev.hostkit.remote.PrefixPathMapper
import com.gpudev.hostkit.remote.TemporaryArtifactPath
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

class TemporaryArtifactPathTest {

    @Test
    fun `prefix mapping places the temp file below the local root so the remote path maps back`() {
        val localRoot = Files.createTempDirectory("gpudev-prefix-").resolve("project").toFile()
        Files.createDirectories(localRoot.toPath())
        val mapper = PrefixPathMapper(
            localRoot = localRoot.absolutePath + "/",
            remoteRoot = "/mnt/nfs/project/"
        )
        try {
            val directory = TemporaryArtifactPath.directoryFor(mapper, projectBasePath = null)

            assertNotNull(directory)
            assertEquals("${localRoot.absolutePath}/.gpudev/tmp", directory!!.toString())
            val remote = mapper.toRemote(directory.toString())
            assertEquals("/mnt/nfs/project/.gpudev/tmp", remote)
            assertEquals(localRoot.absolutePath + "/.gpudev/tmp", mapper.toLocal(remote!!))
        } finally {
            localRoot.deleteRecursively()
        }
    }

    @Test
    fun `identity mapping falls back to the project base path`() {
        val mapper = IdentityPathMapper()
        val base = "/home/alice/project/"

        val directory = TemporaryArtifactPath.directoryFor(mapper, base)

        assertEquals("/home/alice/project/.gpudev/tmp", directory!!.toString())
        assertEquals(directory.toString(), mapper.toRemote(directory.toString()))
    }

    @Test
    fun `windows local root is normalized before mapping`() {
        val mapper = PrefixPathMapper(
            localRoot = "C:\\Users\\alice\\project\\",
            remoteRoot = "/mnt/nfs/project"
        )

        val directory = TemporaryArtifactPath.directoryFor(mapper, projectBasePath = null)

        assertEquals("C:/Users/alice/project/.gpudev/tmp", directory!!.toString())
        assertEquals("/mnt/nfs/project/.gpudev/tmp", mapper.toRemote(directory.toString()))
    }

    @Test
    fun `create makes a unique file inside the mapped temporary directory`() {
        val localRoot = Files.createTempDirectory("gpudev-create-").toFile()
        val mapper = PrefixPathMapper(localRoot.absolutePath, "/mnt/nfs/project")
        try {
            val first = TemporaryArtifactPath.create(mapper, null, suffix = ".ptx")
            val second = TemporaryArtifactPath.create(mapper, null, suffix = ".ptx")

            assertNotNull(first)
            assertNotNull(second)
            assertTrue(first!!.exists())
            assertTrue(second!!.exists())
            assertEquals("${localRoot.absolutePath}/.gpudev/tmp", first.parentFile.absolutePath)
            assertTrue(first.name.startsWith("gpudev-"))
            assertTrue(first.name.endsWith(".ptx"))
            assertTrue(first != second)
        } finally {
            localRoot.deleteRecursively()
        }
    }

    @Test
    fun `no root yields no shared directory so callers can fall back to system temp`() {
        assertEquals(null, TemporaryArtifactPath.directoryFor(IdentityPathMapper(), null))
    }
}
