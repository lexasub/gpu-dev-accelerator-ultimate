/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.vulkan.debug

import com.intellij.openapi.project.Project
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class VulkanDebuggerRegistryTest {

    @Test
    fun `select picks the first available provider in registration order`() {
        val first = status("renderdoc", unavailable = "renderdoccmd not found")
        val second = status("rgp", unavailable = null)

        val selection = VulkanDebuggerRegistry.select(listOf(first, second))

        assertTrue(selection is VulkanDebuggerSelection.Ready)
        assertEquals("rgp", (selection as VulkanDebuggerSelection.Ready).status.provider.id)
    }

    @Test
    fun `select reports every unavailable provider with its reason`() {
        val selection = VulkanDebuggerRegistry.select(
            listOf(
                status("renderdoc", unavailable = "renderdoccmd not found"),
                status("rgp", unavailable = "rgp not found")
            )
        )

        assertTrue(selection is VulkanDebuggerSelection.Unavailable)
        val message = (selection as VulkanDebuggerSelection.Unavailable).message
        assertTrue(message.contains("No Vulkan graphics debugger is available."))
        assertTrue(message.contains("- RenderDoc: renderdoccmd not found"))
        assertTrue(message.contains("- RGP: rgp not found"))
        assertTrue(message.contains("AMD RGP support is not implemented yet"))
    }

    @Test
    fun `select with no provider explains the build instead of throwing`() {
        val selection = VulkanDebuggerRegistry.select(emptyList())

        assertTrue(selection is VulkanDebuggerSelection.Unavailable)
        val message = (selection as VulkanDebuggerSelection.Unavailable).message
        assertTrue(message.contains("no Vulkan debugger provider installed"))
        assertTrue(VulkanDebuggerRegistry.available(emptyList()).isEmpty())
    }

    @Test
    fun `available keeps only providers whose tool was detected`() {
        val statuses = listOf(
            status("renderdoc", unavailable = null),
            status("rgp", unavailable = "rgp not found")
        )

        assertEquals(listOf("renderdoc"), VulkanDebuggerRegistry.available(statuses).map { it.provider.id })
    }

    @Test
    fun `status keeps the original provider availability`() {
        val status = status("renderdoc", unavailable = "install RenderDoc first")

        assertFalse(status.availability.available)
        assertEquals("install RenderDoc first", status.availability.reason)
    }

    private fun status(id: String, unavailable: String?): VulkanDebuggerStatus = VulkanDebuggerStatus(
        provider = FakeProvider(id),
        availability = if (unavailable == null) {
            VulkanDebuggerAvailability.ready()
        } else {
            VulkanDebuggerAvailability.unavailable(unavailable)
        }
    )

    private class FakeProvider(override val id: String) : VulkanDebuggerProvider {
        override val displayName: String get() = if (id == "rgp") "RGP" else "RenderDoc"

        override fun availability(project: Project): VulkanDebuggerAvailability =
            VulkanDebuggerAvailability.ready()

        override fun launch(project: Project, request: VulkanDebugLaunchRequest): VulkanDebuggerOutcome =
            VulkanDebuggerOutcome(id, true, "launched")

        override fun openCapture(project: Project, capture: File): VulkanDebuggerOutcome =
            VulkanDebuggerOutcome(id, true, "opened")
    }
}
