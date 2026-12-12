/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import com.intellij.util.xmlb.XmlSerializer

class ToolchainSettingsMigrationTest {

    @Test
    fun `migrates v1 flat values into local and clion profiles`() {
        val settings = GpuDevSettings()
        settings.loadState(
            GpuDevSettings.State(
                nvccPath = "/opt/cuda/bin/nvcc",
                gpuArch = "sm_90",
                extraNvccFlags = "-O3",
                sanitizerPath = "/opt/cuda/bin/compute-sanitizer",
                ncuPath = "/opt/cuda/bin/ncu",
                toolTimeoutSeconds = 120,
                transferRemoteFiles = true
            )
        )

        val state = settings.state
        assertEquals(GpuDevSettings.State.CURRENT_SCHEMA_VERSION, state.schemaVersion)
        assertEquals(listOf("local", "clion-ssh-default"), state.profiles.map { it.id })
        assertEquals(ToolchainProfile.LOCAL_ID, state.selectedProfileId)

        val local = state.profiles[0]
        assertEquals(ToolchainKind.LOCAL, local.kind)
        assertEquals("Local", local.name)
        assertEquals("/opt/cuda/bin/nvcc", local.nvccPath)
        assertEquals("sm_90", local.gpuArch)
        assertEquals("-O3", local.extraNvccFlags)
        assertEquals(NvccBuildPreset.RELEASE, local.buildPreset)
        assertEquals("/opt/cuda/bin/compute-sanitizer", local.sanitizerPath)
        assertEquals("/opt/cuda/bin/ncu", local.ncuPath)
        assertEquals(120, local.toolTimeoutSeconds)
        assertTrue(local.transferRemoteFiles)

        val clion = state.profiles[1]
        assertEquals(ToolchainKind.CLION_SSH_DEFAULT, clion.kind)
        assertEquals("/opt/cuda/bin/nvcc", clion.nvccPath)
        assertEquals("sm_90", clion.gpuArch)
        assertEquals(NvccBuildPreset.RELEASE, clion.buildPreset)

        // Legacy accessors mirror the selected profile.
        assertEquals("/opt/cuda/bin/nvcc", state.nvccPath)
        assertEquals("sm_90", state.gpuArch)
        assertEquals(120, state.toolTimeoutSeconds)
    }

    @Test
    fun `keeps persisted v2 profiles and the selected id`() {
        val settings = GpuDevSettings()
        settings.loadState(
            GpuDevSettings.State(
                schemaVersion = GpuDevSettings.State.CURRENT_SCHEMA_VERSION,
                profiles = mutableListOf(
                    ToolchainProfile(id = "local", name = "Local", kind = ToolchainKind.LOCAL),
                    ToolchainProfile(
                        id = "gpu",
                        name = "GPU box",
                        kind = ToolchainKind.CLION_SSH_DEFAULT,
                        nvccPath = "/remote/nvcc"
                    )
                ),
                selectedProfileId = "gpu"
            )
        )

        val state = settings.state
        assertEquals(2, state.profiles.size)
        assertEquals("gpu", state.selectedProfileId)
        assertEquals("/remote/nvcc", state.selectedProfile().nvccPath)
        assertEquals("/remote/nvcc", state.nvccPath)
    }

    @Test
    fun `repairs a stale selected id to the first profile`() {        val settings = GpuDevSettings()
        settings.loadState(
            GpuDevSettings.State(
                schemaVersion = GpuDevSettings.State.CURRENT_SCHEMA_VERSION,
                profiles = mutableListOf(ToolchainProfile(id = "only", name = "Only")),
                selectedProfileId = "missing"
            )
        )

        val state = settings.state
        assertEquals("only", state.selectedProfileId)
        assertEquals("only", state.selectedProfile().id)
        assertEquals("only", state.profile(null)?.id)
        assertNull(state.profile("missing"))
    }

    @Test
    fun `round-trips v2 profiles through the IntelliJ state serializer`() {
        val state = GpuDevSettings.State(
            schemaVersion = GpuDevSettings.State.CURRENT_SCHEMA_VERSION,
            profiles = mutableListOf(
                ToolchainProfile(id = "local", name = "Local", kind = ToolchainKind.LOCAL),
                ToolchainProfile(
                    id = "remote",
                    name = "GPU box",
                    kind = ToolchainKind.PLUGIN_SSH_SHARED_FS,
                    nvccPath = "/remote/bin/nvcc",
                    cudaRoot = "/usr/local/cuda-12.4",
                    environment = mutableListOf("CUDA_VISIBLE_DEVICES=0", "HF_TOKEN=hf_example"),
                    gpuArch = "sm_90",
                    toolTimeoutSeconds = 45,
                    remote = ToolchainRemoteSettings(host = "gpu.example", port = 2222, user = "alice"),
                    mapping = ToolchainMappingSettings(
                        mode = PathMappingMode.PREFIX_PAIR,
                        localRoot = "/local/workspace",
                        remoteRoot = "/remote/workspace"
                    )
                )
            ),
            selectedProfileId = "remote"
        )

        val element = XmlSerializer.serialize(state)
        val restored = XmlSerializer.deserialize(element, GpuDevSettings.State::class.java)

        assertEquals(state.profiles, restored.profiles)
        assertEquals("remote", restored.selectedProfileId)
        assertEquals(GpuDevSettings.State.CURRENT_SCHEMA_VERSION, restored.schemaVersion)
    }

    @Test
    fun `deep copy isolates toolkit and environment edits`() {
        val original = ToolchainProfile(cudaRoot = "/usr/local/cuda-12.4", environment = mutableListOf("A=1"))
        val copy = original.deepCopy().apply {
            cudaRoot = "/usr/local/cuda-12.8"
            environment += "B=2"
        }

        assertEquals("/usr/local/cuda-12.4", original.cudaRoot)
        assertEquals(listOf("A=1"), original.environment)
        assertEquals("/usr/local/cuda-12.8", copy.cudaRoot)
        assertEquals(listOf("A=1", "B=2"), copy.environment)
    }

    @Test
    fun `gdb startup presets round-trip and deep copy independently`() {
        val state = GpuDevSettings.State(
            schemaVersion = GpuDevSettings.State.CURRENT_SCHEMA_VERSION,
            profiles = mutableListOf(
                ToolchainProfile(
                    id = "debug",
                    name = "Debug",
                    gdbBreakOnLaunch = true,
                    gdbBreakOnError = true,
                    gdbNoPagination = true,
                    gdbRunOnStart = true
                )
            ),
            selectedProfileId = "debug"
        )

        val restored = XmlSerializer.deserialize(XmlSerializer.serialize(state), GpuDevSettings.State::class.java)
        val profile = restored.profiles.single()
        assertTrue(profile.gdbBreakOnLaunch)
        assertTrue(profile.gdbBreakOnError)
        assertTrue(profile.gdbNoPagination)
        assertTrue(profile.gdbRunOnStart)

        val copy = profile.deepCopy().apply { gdbRunOnStart = false }
        assertTrue(profile.gdbRunOnStart)
        assertFalse(copy.gdbRunOnStart)
    }

    @Test
    fun `xml without gdb preset options loads with every preset off`() {
        val element = XmlSerializer.serialize(
            GpuDevSettings.State(
                schemaVersion = GpuDevSettings.State.CURRENT_SCHEMA_VERSION,
                profiles = mutableListOf(ToolchainProfile(id = "local", name = "Local")),
                selectedProfileId = "local"
            )
        )
        // Emulate XML written before the presets existed: none of the options is present.
        val profileElement = element.profileElements().single()
        listOf("gdbBreakOnLaunch", "gdbBreakOnError", "gdbNoPagination", "gdbRunOnStart").forEach { name ->
            profileElement.childOption(name)?.let { profileElement.removeContent(it) }
        }
        assertNull(profileElement.childOption("gdbBreakOnLaunch"))

        val restored = XmlSerializer.deserialize(element, GpuDevSettings.State::class.java)
        val settings = GpuDevSettings()
        settings.loadState(restored)

        val profile = settings.state.profiles.single()
        assertFalse(profile.gdbBreakOnLaunch)
        assertFalse(profile.gdbBreakOnError)
        assertFalse(profile.gdbNoPagination)
        assertFalse(profile.gdbRunOnStart)
    }

    @Test
    fun `v1 debug toggles migrate into the debug preset`() {
        val settings = GpuDevSettings()
        settings.loadState(GpuDevSettings.State(nvccDebugHost = true, toolTimeoutSeconds = 60))

        val state = settings.state
        assertEquals(GpuDevSettings.State.CURRENT_SCHEMA_VERSION, state.schemaVersion)
        assertEquals(
            listOf(NvccBuildPreset.DEBUG, NvccBuildPreset.DEBUG),
            state.profiles.map { it.buildPreset }
        )
        assertTrue(state.profiles.none { it.nvccDebugHost || it.nvccDebugDevice })
        // The legacy mirror fields follow the migrated profiles instead of keeping the toggles alive.
        assertEquals(false, state.nvccDebugDevice)
    }

    @Test
    fun `v2 debug toggles migrate into the debug preset and are cleared`() {
        val settings = GpuDevSettings()
        settings.loadState(
            GpuDevSettings.State(
                schemaVersion = 2,
                profiles = mutableListOf(
                    ToolchainProfile(id = "plain", name = "Plain"),
                    ToolchainProfile(id = "host", name = "Host (-g)", nvccDebugHost = true),
                    ToolchainProfile(id = "device", name = "Device (-G)", nvccDebugDevice = true)
                ),
                selectedProfileId = "plain"
            )
        )

        val state = settings.state
        assertEquals(GpuDevSettings.State.CURRENT_SCHEMA_VERSION, state.schemaVersion)
        assertEquals(
            listOf(NvccBuildPreset.RELEASE, NvccBuildPreset.DEBUG, NvccBuildPreset.DEBUG),
            state.profiles.map { it.buildPreset }
        )
        assertTrue(state.profiles.none { it.nvccDebugHost || it.nvccDebugDevice })
    }

    @Test
    fun `preset is persisted by stable name`() {
        val state = GpuDevSettings.State(
            schemaVersion = GpuDevSettings.State.CURRENT_SCHEMA_VERSION,
            profiles = mutableListOf(
                ToolchainProfile(id = "profile", name = "Profile", buildPreset = NvccBuildPreset.PROFILE)
            ),
            selectedProfileId = "profile"
        )

        val element = XmlSerializer.serialize(state)
        val presetOption = element.profileElements().single().childOption("buildPreset")
        assertEquals("PROFILE", presetOption?.getAttributeValue("value"))

        val restored = XmlSerializer.deserialize(element, GpuDevSettings.State::class.java)
        assertEquals(NvccBuildPreset.PROFILE, restored.profiles.single().buildPreset)
    }

    @Test
    fun `unknown or missing preset falls back to release`() {
        val state = GpuDevSettings.State(
            schemaVersion = GpuDevSettings.State.CURRENT_SCHEMA_VERSION,
            profiles = mutableListOf(
                ToolchainProfile(id = "profile", name = "Profile", buildPreset = NvccBuildPreset.PROFILE)
            ),
            selectedProfileId = "profile"
        )

        val unknownElement = XmlSerializer.serialize(state)
        unknownElement.profileElements().single().childOption("buildPreset")
            ?.setAttribute("value", "EXPERIMENTAL")
        val fromUnknown = XmlSerializer.deserialize(unknownElement, GpuDevSettings.State::class.java)
        assertEquals(NvccBuildPreset.RELEASE, fromUnknown.profiles.single().buildPreset)

        // A pre-preset XML profile has no buildPreset option at all, and unknown options are ignored.
        val missingElement = XmlSerializer.serialize(state)
        val profileElement = missingElement.profileElements().single()
        profileElement.childOption("buildPreset")?.let { profileElement.removeContent(it) }
        profileElement.addContent(
            org.jdom.Element("option").setAttribute("name", "futurePreset").setAttribute("value", "QUANTUM")
        )
        val fromMissing = XmlSerializer.deserialize(missingElement, GpuDevSettings.State::class.java)
        assertEquals(NvccBuildPreset.RELEASE, fromMissing.profiles.single().buildPreset)
    }

    @Test
    fun `pre-preset xml with a debug toggle migrates on load`() {
        val legacy = GpuDevSettings.State(
            schemaVersion = 2,
            profiles = mutableListOf(
                ToolchainProfile(id = "host", name = "Host", nvccDebugHost = true)
            ),
            selectedProfileId = "host"
        )
        val element = XmlSerializer.serialize(legacy)
        val profileElement = element.profileElements().single()
        // Emulate v2 XML: no buildPreset option, the toggle is the only debug request.
        profileElement.childOption("buildPreset")?.let { profileElement.removeContent(it) }
        val restored = XmlSerializer.deserialize(element, GpuDevSettings.State::class.java)

        val settings = GpuDevSettings()
        settings.loadState(restored)

        val profile = settings.state.profiles.single()
        assertEquals(NvccBuildPreset.DEBUG, profile.buildPreset)
        assertEquals(false, profile.nvccDebugHost)
        assertEquals(GpuDevSettings.State.CURRENT_SCHEMA_VERSION, settings.state.schemaVersion)
    }

    @Test
    fun `xml without a flavor loads as CUDA`() {
        val state = GpuDevSettings.State(
            schemaVersion = GpuDevSettings.State.CURRENT_SCHEMA_VERSION,
            profiles = mutableListOf(
                ToolchainProfile(id = "old", name = "Old", kind = ToolchainKind.LOCAL)
            ),
            selectedProfileId = "old"
        )
        val element = XmlSerializer.serialize(state)
        val profileElement = element.profileElements().single()
        profileElement.childOption("flavor")?.let { profileElement.removeContent(it) }
        assertNull(profileElement.childOption("flavor"))

        val restored = XmlSerializer.deserialize(element, GpuDevSettings.State::class.java)
        val settings = GpuDevSettings()
        settings.loadState(restored)

        assertEquals(ToolchainFlavor.CUDA, settings.state.profiles.single().flavor)
    }

    @Test
    fun `a Vulkan flavor and its tool paths round-trip`() {
        val state = GpuDevSettings.State(
            schemaVersion = GpuDevSettings.State.CURRENT_SCHEMA_VERSION,
            profiles = mutableListOf(
                ToolchainProfile(
                    id = "vk",
                    name = "Vulkan",
                    flavor = ToolchainFlavor.VULKAN,
                    vulkanSdk = "/opt/vulkan-sdk/1.4.321.0",
                    glslcPath = "/opt/vulkan-sdk/1.4.321.0/bin/glslc",
                    glslangValidatorPath = "/usr/bin/glslangValidator",
                    spirvDisPath = "/usr/bin/spirv-dis",
                    spirvValPath = "/usr/bin/spirv-val",
                    vulkanInfoPath = "/usr/bin/vulkaninfo",
                    renderdocPath = "/usr/bin/renderdoccmd"
                )
            ),
            selectedProfileId = "vk"
        )

        val restored = XmlSerializer.deserialize(XmlSerializer.serialize(state), GpuDevSettings.State::class.java)
        val profile = restored.profiles.single()
        assertEquals(ToolchainFlavor.VULKAN, profile.flavor)
        assertEquals("/opt/vulkan-sdk/1.4.321.0", profile.vulkanSdk)
        assertEquals("/opt/vulkan-sdk/1.4.321.0/bin/glslc", profile.glslcPath)
        assertEquals("/usr/bin/glslangValidator", profile.glslangValidatorPath)
        assertEquals("/usr/bin/spirv-dis", profile.spirvDisPath)
        assertEquals("/usr/bin/spirv-val", profile.spirvValPath)
        assertEquals("/usr/bin/vulkaninfo", profile.vulkanInfoPath)
        assertEquals("/usr/bin/renderdoccmd", profile.renderdocPath)
    }

    private fun org.jdom.Element.profileElements(): List<org.jdom.Element> =
        descendantsNamed("ToolchainProfile").toList()

    private fun org.jdom.Element.childOption(optionName: String): org.jdom.Element? =
        descendantsNamed("option").firstOrNull { it.getAttributeValue("name") == optionName }

    private fun org.jdom.Element.descendantsNamed(elementName: String): Sequence<org.jdom.Element> =
        sequence {
            content.filterIsInstance<org.jdom.Element>().forEach { child ->
                if (child.name == elementName) yield(child)
                yieldAll(child.descendantsNamed(elementName))
            }
        }
}
