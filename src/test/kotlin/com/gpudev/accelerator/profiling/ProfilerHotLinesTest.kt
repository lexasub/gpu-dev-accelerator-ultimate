package com.gpudev.accelerator.profiling

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProfilerHotLinesTest {
    @Test
    fun `ranks lines by the selected metric descending`() {
        val metrics = listOf(
            mapped(10, BYTES_SUM, 5.0),
            mapped(20, BYTES_SUM, 20.0),
            mapped(30, BYTES_SUM, 3.0)
        )

        val rows = ProfilerHotLines.rank(metrics, BYTES_SUM)

        assertEquals(listOf(20, 10, 30), rows.map { it.sourceLine })
        assertEquals(listOf(20.0, 5.0, 3.0), rows.map { it.value })
        assertEquals(BYTES_SUM, rows.first().metricName)
        assertEquals("byte", rows.first().unit)
    }

    @Test
    fun `a different metric selection reorders the same lines`() {
        val metrics = listOf(
            mapped(10, BYTES_SUM, 900.0),
            mapped(10, HIT_RATE, 0.9, "%"),
            mapped(20, BYTES_SUM, 100.0),
            mapped(20, HIT_RATE, 0.1, "%")
        )

        assertEquals(listOf(10, 20), ProfilerHotLines.rank(metrics, BYTES_SUM).map { it.sourceLine })
        assertEquals(listOf(10, 20), ProfilerHotLines.rank(metrics, HIT_RATE).map { it.sourceLine })
        assertEquals(
            listOf(0.9, 0.1),
            ProfilerHotLines.rank(metrics, HIT_RATE).map { it.value }
        )
    }

    @Test
    fun `sum metrics add repeated rows while other metrics average them`() {
        val metrics = listOf(
            mapped(10, BYTES_SUM, 10.0, kernel = "kernel_a"),
            mapped(10, BYTES_SUM, 30.0, kernel = "kernel_b"),
            mapped(20, HIT_RATE, 0.4, "%", kernel = "kernel_a"),
            mapped(20, HIT_RATE, 0.8, "%", kernel = "kernel_b")
        )

        val bytes = ProfilerHotLines.rank(metrics, BYTES_SUM).single()
        assertEquals(40.0, bytes.value, EPSILON)
        assertEquals(2, bytes.sampleCount)
        assertEquals(listOf("kernel_a", "kernel_b"), bytes.kernels)

        val hitRate = ProfilerHotLines.rank(metrics, HIT_RATE).single()
        assertEquals(0.6, hitRate.value, EPSILON)
        assertEquals(2, hitRate.sampleCount)
    }

    @Test
    fun `a line carrying several metrics only contributes the selected one`() {
        val metrics = listOf(
            mapped(10, BYTES_SUM, 100.0),
            mapped(10, HIT_RATE, 1.0, "%"),
            mapped(20, HIT_RATE, 0.5, "%")
        )

        val bytes = ProfilerHotLines.rank(metrics, BYTES_SUM).single()
        assertEquals(10, bytes.sourceLine)
        assertEquals(100.0, bytes.value, EPSILON)
        assertEquals(1, bytes.sampleCount)

        val hitRate = ProfilerHotLines.rank(metrics, HIT_RATE)
        assertEquals(listOf(10, 20), hitRate.map { it.sourceLine })
        assertEquals(listOf(1.0, 0.5), hitRate.map { it.value })
    }

    @Test
    fun `aggregation rule sums sum-suffixed names and counter units and averages the rest`() {
        assertEquals(HotLineAggregation.SUM, ProfilerHotLines.aggregationRule("dram__bytes.sum", "byte"))
        assertEquals(HotLineAggregation.SUM, ProfilerHotLines.aggregationRule("custom_counter", "sector"))
        assertEquals(HotLineAggregation.SUM, ProfilerHotLines.aggregationRule("smsp__inst_executed", "inst"))
        assertEquals(
            HotLineAggregation.AVERAGE,
            ProfilerHotLines.aggregationRule("sm__throughput.avg.pct_of_peak_sustained_elapsed", "%")
        )
        assertEquals(HotLineAggregation.AVERAGE, ProfilerHotLines.aggregationRule("latency", "ns"))
    }

    @Test
    fun `unmapped rows never rank and available metrics lists only mapped names`() {
        val metrics = listOf(
            mapped(null, BYTES_SUM, 100.0),
            mapped(0, BYTES_SUM, 50.0),
            mapped(12, "dram__bytes.sum", 7.0),
            mapped(15, HIT_RATE, 0.5, "%")
        )

        assertEquals(listOf(BYTES_SUM, HIT_RATE), ProfilerHotLines.availableMetrics(metrics))
        assertEquals(listOf(12), ProfilerHotLines.rank(metrics, BYTES_SUM).map { it.sourceLine })
        assertTrue(ProfilerHotLines.rank(metrics, "not_mapped_anywhere").isEmpty())
    }

    @Test
    fun `empty input blank metric and zero limit yield an empty ranking`() {
        assertTrue(ProfilerHotLines.rank(emptyList(), BYTES_SUM).isEmpty())
        assertTrue(ProfilerHotLines.rank(listOf(mapped(10, BYTES_SUM, 1.0)), null).isEmpty())
        assertTrue(ProfilerHotLines.rank(listOf(mapped(10, BYTES_SUM, 1.0)), " ").isEmpty())
        assertTrue(ProfilerHotLines.rank(listOf(mapped(10, BYTES_SUM, 1.0)), BYTES_SUM, limit = 0).isEmpty())
        assertTrue(ProfilerHotLines.rank(listOf(mapped(10, BYTES_SUM, 1.0)), BYTES_SUM, limit = -5).isEmpty())
    }

    @Test
    fun `limit keeps the hottest rows and ties fall back to ascending line`() {
        val metrics = listOf(
            mapped(30, BYTES_SUM, 10.0),
            mapped(5, BYTES_SUM, 10.0),
            mapped(9, BYTES_SUM, 99.0)
        )

        assertEquals(listOf(9, 5), ProfilerHotLines.rank(metrics, BYTES_SUM, limit = 2).map { it.sourceLine })
        assertEquals(listOf(9, 5, 30), ProfilerHotLines.rank(metrics, BYTES_SUM).map { it.sourceLine })
    }

    @Test
    fun `table projection keeps the documented column order`() {
        val entry = HotLineEntry(
            sourceLine = 42,
            metricName = BYTES_SUM,
            value = 12.5,
            unit = "byte",
            kernels = listOf("kernel_a", "kernel_b"),
            sampleCount = 2
        )

        assertEquals(4, HotLineTableProjection.columnCount)
        assertEquals(listOf("Line", "Metric", "Value", "Kernel"), (0 until 4).map(HotLineTableProjection::columnName))
        assertEquals(42, HotLineTableProjection.valueAt(entry, 0))
        assertEquals(BYTES_SUM, HotLineTableProjection.valueAt(entry, 1))
        assertEquals(12.5, HotLineTableProjection.valueAt(entry, 2))
        assertEquals("kernel_a, kernel_b", HotLineTableProjection.valueAt(entry, 3))
    }

    private companion object {
        const val EPSILON = 1e-9
        const val BYTES_SUM = "dram__bytes.sum"
        const val HIT_RATE = "l1tex__t_sector_hit_rate.avg.pct_of_peak_sustained_active"

        fun mapped(
            line: Int?,
            metricName: String,
            value: Double,
            unit: String = "byte",
            kernel: String? = "kernel"
        ): MappedProfilerMetric = MappedProfilerMetric(
            metric = ProfilerMetric(kernel, metricName, value, unit, sourceLine = line),
            sourceLine = line,
            sassOutputLines = emptyList(),
            ptxOutputLines = emptyList()
        )
    }
}
