package com.jakubjirak.gpudev.profilerui.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NcuComparisonTest {
    @Test
    fun `matches rows by kernel and metric and computes absolute and relative deltas`() {
        val result = NcuComparison.compare(
            baseline = listOf(
                metric("kernel_a", "gpu__time_duration.sum", 100.0, "ns"),
                metric("kernel_a", "sm__cycles_elapsed.avg", 1000.0, "cycle")
            ),
            candidate = listOf(
                metric("kernel_a", "gpu__time_duration.sum", 120.0, "ns"),
                metric("kernel_a", "sm__cycles_elapsed.avg", 900.0, "cycle")
            )
        )

        assertEquals(2, result.deltas.size)
        val duration = result.deltas.single { it.key.metricName == "gpu__time_duration.sum" }
        assertEquals(20.0, duration.absoluteDelta!!, EPSILON)
        assertEquals(0.2, duration.relativeDelta!!, EPSILON)
        assertEquals(NcuDeltaVerdict.REGRESSION, duration.verdict)

        val cycles = result.deltas.single { it.key.metricName == "sm__cycles_elapsed.avg" }
        assertEquals(-100.0, cycles.absoluteDelta!!, EPSILON)
        assertEquals(-0.1, cycles.relativeDelta!!, EPSILON)
        assertEquals(NcuDeltaVerdict.IMPROVEMENT, cycles.verdict)
    }

    @Test
    fun `respects metric direction for improvement and regression`() {
        val result = NcuComparison.compare(
            baseline = listOf(
                metric("k", "sm__throughput.avg.pct_of_peak_sustained_elapsed", 40.0, "%"),
                metric("k", "sm__warps_active.avg.pct_of_peak_sustained_active", 50.0, "%"),
                metric("k", "dram__bytes.sum", 100.0, "byte")
            ),
            candidate = listOf(
                metric("k", "sm__throughput.avg.pct_of_peak_sustained_elapsed", 30.0, "%"),
                metric("k", "sm__warps_active.avg.pct_of_peak_sustained_active", 60.0, "%"),
                metric("k", "dram__bytes.sum", 150.0, "byte")
            )
        )

        val byName = result.deltas.associateBy { it.key.metricName }
        assertEquals(MetricDirection.HIGHER_IS_BETTER, byName.getValue("sm__throughput.avg.pct_of_peak_sustained_elapsed").direction)
        assertEquals(NcuDeltaVerdict.REGRESSION, byName.getValue("sm__throughput.avg.pct_of_peak_sustained_elapsed").verdict)
        assertEquals(NcuDeltaVerdict.IMPROVEMENT, byName.getValue("sm__warps_active.avg.pct_of_peak_sustained_active").verdict)
        assertEquals(MetricDirection.UNKNOWN, byName.getValue("dram__bytes.sum").direction)
        assertEquals(NcuDeltaVerdict.UNKNOWN, byName.getValue("dram__bytes.sum").verdict)
        assertEquals(1, result.regressions.size)
        assertEquals(1, result.improvements.size)
    }

    @Test
    fun `higher is better rules win when a name also contains a lower is better token`() {
        assertEquals(
            MetricDirection.HIGHER_IS_BETTER,
            MetricDirections.directionFor("sm__throughput.avg.pct_of_peak_sustained_elapsed", "%")
        )
        assertEquals(MetricDirection.LOWER_IS_BETTER, MetricDirections.directionFor("gpu__time_duration.sum", "ns"))
        assertEquals(MetricDirection.LOWER_IS_BETTER, MetricDirections.directionFor("smsp__average_warp_latency_per_inst_issued.ratio", ""))
        assertEquals(MetricDirection.HIGHER_IS_BETTER, MetricDirections.directionFor("custom_metric", "%"))
        assertEquals(MetricDirection.LOWER_IS_BETTER, MetricDirections.directionFor("custom_metric", "nsecond"))
        assertEquals(MetricDirection.UNKNOWN, MetricDirections.directionFor("dram__bytes.sum", "byte"))
    }

    @Test
    fun `keeps metrics and kernels that exist on only one side`() {
        val result = NcuComparison.compare(
            baseline = listOf(
                metric("shared", "sm__cycles_elapsed.avg", 10.0, "cycle"),
                metric("baseline_only_kernel", "sm__cycles_elapsed.avg", 20.0, "cycle"),
                metric("shared", "baseline_only_metric", 30.0, "")
            ),
            candidate = listOf(
                metric("shared", "sm__cycles_elapsed.avg", 12.0, "cycle"),
                metric("candidate_only_kernel", "sm__cycles_elapsed.avg", 40.0, "cycle"),
                metric("shared", "candidate_only_metric", 50.0, "")
            )
        )

        val onlyBaseline = result.onlyInBaseline.map { it.key }
        val onlyCandidate = result.onlyInCandidate.map { it.key }
        assertEquals(
            setOf(
                NcuMetricKey("baseline_only_kernel", "sm__cycles_elapsed.avg"),
                NcuMetricKey("shared", "baseline_only_metric")
            ),
            onlyBaseline.toSet()
        )
        assertEquals(
            setOf(
                NcuMetricKey("candidate_only_kernel", "sm__cycles_elapsed.avg"),
                NcuMetricKey("shared", "candidate_only_metric")
            ),
            onlyCandidate.toSet()
        )
        assertNull(result.onlyInBaseline.first().candidateValue)
        assertNull(result.onlyInBaseline.first().absoluteDelta)
        assertNull(result.onlyInBaseline.first().relativeDelta)
        assertEquals(3, result.kernelSummaries.size)
        val shared = result.kernelSummaries.single { it.kernelName == "shared" }
        assertEquals(3, shared.metricCount)
        assertEquals(1, shared.onlyInBaselineCount)
        assertEquals(1, shared.onlyInCandidateCount)
    }

    @Test
    fun `zero baseline yields absolute delta without relative delta or crash`() {
        val result = NcuComparison.compare(
            baseline = listOf(metric("k", "sm__warps_active.avg.pct_of_peak_sustained_active", 0.0, "%")),
            candidate = listOf(metric("k", "sm__warps_active.avg.pct_of_peak_sustained_active", 5.0, "%"))
        )

        val delta = result.deltas.single()
        assertEquals(5.0, delta.absoluteDelta!!, EPSILON)
        assertNull(delta.relativeDelta)
        assertEquals(0.0, delta.impact, EPSILON)
        assertEquals(NcuDeltaVerdict.IMPROVEMENT, delta.verdict)
    }

    @Test
    fun `unchanged values are reported as unchanged`() {
        val result = NcuComparison.compare(
            baseline = listOf(metric("k", "gpu__time_duration.sum", 7.5, "ns")),
            candidate = listOf(metric("k", "gpu__time_duration.sum", 7.5, "ns"))
        )

        assertEquals(NcuDeltaVerdict.UNCHANGED, result.deltas.single().verdict)
        assertEquals(0.0, result.deltas.single().impact, EPSILON)
    }

    @Test
    fun `sorts by impact with one-sided rows last`() {
        val result = NcuComparison.compare(
            baseline = listOf(
                metric("k", "sm__cycles_elapsed.avg", 100.0, "cycle"),
                metric("k", "gpu__time_duration.sum", 100.0, "ns"),
                metric("k", "sm__inst_executed.sum", 100.0, "inst"),
                metric("k", "removed_metric", 1.0, "")
            ),
            candidate = listOf(
                metric("k", "sm__cycles_elapsed.avg", 110.0, "cycle"),
                metric("k", "gpu__time_duration.sum", 70.0, "ns"),
                metric("k", "sm__inst_executed.sum", 150.0, "inst")
            )
        )

        assertEquals(
            listOf("sm__inst_executed.sum", "gpu__time_duration.sum", "sm__cycles_elapsed.avg", "removed_metric"),
            result.sortedByImpact.map { it.key.metricName }
        )
    }

    @Test
    fun `collapses duplicate rows by summing sum metrics and averaging the rest`() {
        val result = NcuComparison.compare(
            baseline = listOf(
                metric("k", "smsp__inst_executed.sum", 10.0, "inst"),
                metric("k", "smsp__inst_executed.sum", 20.0, "inst"),
                metric("k", "sm__cycles_elapsed.avg", 10.0, "cycle"),
                metric("k", "sm__cycles_elapsed.avg", 30.0, "cycle")
            ),
            candidate = listOf(metric("k", "smsp__inst_executed.sum", 40.0, "inst"))
        )

        val byName = result.deltas.associateBy { it.key.metricName }
        assertEquals(30.0, byName.getValue("smsp__inst_executed.sum").baselineValue!!, EPSILON)
        assertEquals(40.0, byName.getValue("smsp__inst_executed.sum").candidateValue!!, EPSILON)
        assertEquals(20.0, byName.getValue("sm__cycles_elapsed.avg").baselineValue!!, EPSILON)
        assertEquals(NcuDeltaVerdict.ONLY_IN_BASELINE, byName.getValue("sm__cycles_elapsed.avg").verdict)
    }

    @Test
    fun `summary line counts regressions improvements and one-sided rows`() {
        val result = NcuComparison.compare(
            baseline = listOf(
                metric("k", "gpu__time_duration.sum", 100.0, "ns"),
                metric("k", "sm__warps_active.avg.pct_of_peak_sustained_active", 40.0, "%"),
                metric("k", "baseline_only", 1.0, "")
            ),
            candidate = listOf(
                metric("k", "gpu__time_duration.sum", 90.0, "ns"),
                metric("k", "sm__warps_active.avg.pct_of_peak_sustained_active", 30.0, "%"),
                metric("k", "candidate_only", 1.0, "")
            )
        )

        assertEquals(
            "4 metric(s) · 1 regression(s) · 1 improvement(s) · 1 only in A · 1 only in B",
            result.summaryLine()
        )
        assertTrue(result.sortedByImpact.first().verdict == NcuDeltaVerdict.REGRESSION)
    }

    private companion object {
        const val EPSILON = 1e-9

        fun metric(kernelName: String?, metricName: String, value: Double, unit: String) =
            ReportMetric(kernelName, metricName, value, unit)
    }
}
