package com.gpudev.accelerator.profiling

import com.gpudev.accelerator.cuda.ptx.SourceLineReference
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ProfilerLineMapperTest {
    @Test
    fun `maps a source-correlated kernel metric to matching assembly function rows`() {
        val sourcePath = "/local/workspace/kernels/kernel.cu"
        val remoteSource = "/remote/workspace/kernels/kernel.cu"
        val sass = listOf(
            SourceLineReference(15, remoteSource, 42, "_Z6kernelPf"),
            SourceLineReference(16, remoteSource, 42, "_Z6kernelPf"),
            SourceLineReference(90, remoteSource, 42, "_Z6otherPf")
        )
        val ptx = listOf(SourceLineReference(28, remoteSource, 42, "_Z6kernelPf"))
        val measurements = listOf(
            ProfilerMetric(
                kernelName = "_Z6kernelPf",
                metricName = "sm__inst_executed.sum",
                value = 18.0,
                unit = "inst",
                sourceFile = remoteSource,
                sourceLine = 42
            )
        )

        val mapped = ProfilerLineMapper.map(sourcePath, measurements, sass, ptx) { remotePath ->
            remotePath.replace("/remote/workspace", "/local/workspace")
        }

        assertEquals(42, mapped.single().sourceLine)
        assertEquals(listOf(15, 16), mapped.single().sassOutputLines)
        assertEquals(listOf(28), mapped.single().ptxOutputLines)
    }

    @Test
    fun `keeps aggregate and mismatched kernel metrics off assembly lines`() {
        val sourcePath = "/workspace/kernels/kernel.cu"
        val remoteSource = "/remote/workspace/kernels/kernel.cu"
        val sass = listOf(SourceLineReference(15, remoteSource, 42, "_Z6kernelPf"))
        val measurements = listOf(
            ProfilerMetric("_Z6kernelPf", "duration", 1.5, "ms"),
            ProfilerMetric(
                "_Z6differentPf",
                "memory throughput",
                0.7,
                "ratio",
                sourceFile = remoteSource,
                sourceLine = 42
            )
        )

        val mapped = ProfilerLineMapper.map(
            sourcePath,
            measurements,
            sass,
            emptyList()
        ) { remotePath -> remotePath.replace("/remote/workspace", "/workspace") }

        assertEquals(null, mapped[0].sourceLine)
        assertEquals(emptyList<Int>(), mapped[0].sassOutputLines)
        assertEquals(42, mapped[1].sourceLine)
        assertEquals(emptyList<Int>(), mapped[1].sassOutputLines)
    }

    @Test
    fun `does not map a record from a different source file`() {
        val mapped = ProfilerLineMapper.map(
            "/workspace/kernels/kernel.cu",
            listOf(
                ProfilerMetric(
                    "_Z6kernelPf",
                    "memory throughput",
                    0.7,
                    "ratio",
                    sourceFile = "/remote/other/kernel.cu",
                    sourceLine = 42
                )
            ),
            listOf(SourceLineReference(15, "/remote/workspace/kernels/kernel.cu", 42, "_Z6kernelPf")),
            emptyList()
        )

        assertEquals(null, mapped.single().sourceLine)
        assertEquals(emptyList<Int>(), mapped.single().sassOutputLines)
    }
}
