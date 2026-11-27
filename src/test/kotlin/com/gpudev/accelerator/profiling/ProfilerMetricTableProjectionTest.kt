package com.gpudev.accelerator.profiling

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ProfilerMetricTableProjectionTest {
    @Test
    fun `projects metric and optional source line into shared columns`() {
        val metric = ProfilerMetric("kernel", "sm__cycles_elapsed.avg", 12.5, "cycle")

        assertEquals(5, ProfilerMetricTableProjection.columnCount)
        assertEquals(
            listOf("Kernel", "Metric", "Value", "Unit", "Source line"),
            (0 until ProfilerMetricTableProjection.columnCount).map(ProfilerMetricTableProjection::columnName)
        )
        assertEquals("kernel", ProfilerMetricTableProjection.valueAt(metric, null, 0))
        assertEquals("sm__cycles_elapsed.avg", ProfilerMetricTableProjection.valueAt(metric, null, 1))
        assertEquals(12.5, ProfilerMetricTableProjection.valueAt(metric, null, 2))
        assertEquals("cycle", ProfilerMetricTableProjection.valueAt(metric, null, 3))
        assertEquals("", ProfilerMetricTableProjection.valueAt(metric, null, 4))
        assertEquals("42", ProfilerMetricTableProjection.valueAt(metric, 42, 4))
    }
}
