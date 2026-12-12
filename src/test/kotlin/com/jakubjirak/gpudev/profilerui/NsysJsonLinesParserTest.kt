package com.jakubjirak.gpudev.profilerui

import com.jakubjirak.gpudev.profilerui.model.NsysEventKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files

class NsysJsonLinesParserTest {
    @Test
    fun `CUDA tables keep their historical kinds names lanes and details`() {
        withFixture(
            """{"table":"StringIds","id":1,"value":"_Z6kernelPf"}""",
            """{"table":"StringIds","id":2,"value":"cudaLaunchKernel"}""",
            """{"table":"CUPTI_ACTIVITY_KIND_KERNEL","start":100,"end":350,"deviceId":0,""" +
                """"streamId":4,"correlationId":9,"demangledName":1,"gridX":16,""" +
                """"gridY":1,"gridZ":1,"blockX":128,"blockY":1,"blockZ":1,""" +
                """"registersPerThread":24}""",
            """{"table":"CUPTI_ACTIVITY_KIND_MEMCPY","start":50,"end":90,""" +
                """"deviceId":0,"streamId":4,"bytes":8192}""",
            """{"table":"CUPTI_ACTIVITY_KIND_RUNTIME","start":20,"end":30,""" +
                """"globalTid":7,"nameId":2,"correlationId":9}"""
        ) { parsed ->
            assertEquals(3, parsed.model.events.size)
            assertEquals(330L, parsed.model.durationNs)
            assertTrue(parsed.diagnostics.isEmpty())

            val kernel = parsed.model.events.single { it.kind == NsysEventKind.KERNEL }
            assertEquals("_Z6kernelPf", kernel.name)
            assertEquals("GPU 0 · stream 4", kernel.lane)
            assertEquals("16×1×1", kernel.details["grid"])
            assertFalse("table" in kernel.details)

            val memcpy = parsed.model.events.single { it.kind == NsysEventKind.MEMCPY }
            assertEquals("CUDA memcpy", memcpy.name)
            assertEquals("GPU 0 · stream 4", memcpy.lane)
            assertEquals("8192", memcpy.details["bytes"])

            val api = parsed.model.events.single { it.kind == NsysEventKind.CUDA_API }
            assertEquals("cudaLaunchKernel", api.name)
            assertEquals("CUDA API · thread 7", api.lane)
            assertFalse("table" in api.details)
        }
    }

    @Test
    fun `Vulkan-like activity and inferred tables surface while malformed rows are ignored`() {
        withFixture(
            """{"table":"StringIds","id":1,"value":"vkCmdDispatch"}""",
            """{"table":"StringIds","id":2,"value":"dispatch_compute"}""",
            """{"table":"StringIds","id":3,"value":"vkQueueSubmit"}""",
            """{"table":"VULKAN_API","start":100,"end":200,"globalTid":42,"nameId":3,"correlationId":7}""",
            """{"table":"VULKAN_GPU_WORK","start":150,"end":400,"deviceId":0,"queueId":2,"nameId":2}""",
            """{"table":"VULKAN_MEMCPY","start":420,"end":480,"deviceId":0,"queueId":5}""",
            """{"table":"OPENGL_GPU_WORK","start":500,"end":650,"deviceId":1,"nameId":2}""",
            "this line is not JSON",
            """{"table":"VULKAN_API","end":500}""",
            """{"table":"VULKAN_API","start":600,"end":500}""",
            """{"table":"VULKAN_API","start":-5,"end":100}""",
            """{"table":"NVTX_EVENTS","start":0,"end":10}""",
            """{"table":"CUPTI_ACTIVITY_KIND_SYNCHRONIZATION","start":0,"end":10}"""
        ) { parsed ->
            assertEquals(4, parsed.model.events.size)
            assertTrue(parsed.diagnostics.isEmpty())
            assertEquals(550L, parsed.model.durationNs)

            val api = parsed.model.events.single { it.kind == NsysEventKind.API }
            assertEquals("vkQueueSubmit", api.name)
            assertEquals("Vulkan API · thread 42", api.lane)
            assertEquals("7", api.details["correlation"])
            assertEquals("VULKAN_API", api.details["table"])

            val gpuWork = parsed.model.events.single { it.details["table"] == "VULKAN_GPU_WORK" }
            assertEquals("GPU 0 · queue 2", gpuWork.lane)
            assertEquals("VULKAN_GPU_WORK", gpuWork.details["table"])

            val memcpy = parsed.model.events.single { it.kind == NsysEventKind.MEMCPY }
            assertEquals("Vulkan memcpy", memcpy.name)
            assertEquals("GPU 0 · queue 5", memcpy.lane)
            assertEquals("VULKAN_MEMCPY", memcpy.details["table"])

            val inferredWork = parsed.model.events.single { it.name == "dispatch_compute" && it.lane == "GPU 1 · stream 0" }
            assertEquals(NsysEventKind.GPU_WORK, inferredWork.kind)
            assertEquals("OPENGL_GPU_WORK", inferredWork.details["table"])

            assertEquals(
                listOf("GPU 0 · queue 2", "GPU 0 · queue 5", "GPU 1 · stream 0", "Vulkan API · thread 42"),
                parsed.model.tracks.map { it.name }
            )
        }
    }

    @Test
    fun `report with only unrelated tables is empty and gets a generic diagnostic`() {
        withFixture(
            """{"table":"NVTX_EVENTS","start":0,"end":10}""",
            """{"table":"CUPTI_ACTIVITY_KIND_SYNCHRONIZATION","start":0,"end":10}"""
        ) { parsed ->
            assertTrue(parsed.model.events.isEmpty())
            assertTrue(parsed.diagnostics.single().message.contains("no supported GPU or API activity"))
        }
    }

    private fun withFixture(vararg lines: String, assertions: (ImportedNsysReport) -> Unit) {
        val file: File = Files.createTempFile("profiler-vulkan-fixture-", ".jsonl").toFile()
        try {
            file.writeText(lines.joinToString("\n"))
            assertions(NsysJsonLinesParser.parse(file, "trace.nsys-rep"))
        } finally {
            file.delete()
        }
    }
}
