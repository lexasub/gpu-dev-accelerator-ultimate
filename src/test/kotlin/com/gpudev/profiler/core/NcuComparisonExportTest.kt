package com.gpudev.profiler.core

import com.gpudev.profiler.model.MetricDirection
import com.gpudev.profiler.model.NcuComparison
import com.gpudev.profiler.model.NcuComparisonResult
import com.gpudev.profiler.model.NcuDeltaVerdict
import com.gpudev.profiler.model.NcuMetricDelta
import com.gpudev.profiler.model.NcuMetricKey
import com.gpudev.profiler.model.ReportMetric
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NcuComparisonExportTest {

    private fun delta(
        kernel: String?,
        metric: String,
        baseline: Double?,
        candidate: Double?,
        verdict: NcuDeltaVerdict
    ) = NcuMetricDelta(
        key = NcuMetricKey(kernel, metric),
        baselineValue = baseline,
        candidateValue = candidate,
        unit = "ns",
        direction = MetricDirection.LOWER_IS_BETTER,
        verdict = verdict
    )

    private fun result(
        vararg deltas: NcuMetricDelta,
        baselineLabel: String? = "baseline.ncu-rep",
        candidateLabel: String? = "candidate.ncu-rep"
    ) = NcuComparisonResult(deltas.toList(), baselineLabel, candidateLabel)

    @Test
    fun `csv starts with the fixed column order and renders one row per metric`() {
        val csv = NcuComparisonExport.toCsv(
            result(
                delta("k", "gpu__time_duration.sum", 100.0, 120.0, NcuDeltaVerdict.REGRESSION),
                NcuMetricDelta(
                    key = NcuMetricKey("k", "dram__bytes.sum"),
                    baselineValue = 100.0,
                    candidateValue = 90.0,
                    unit = "byte",
                    direction = MetricDirection.UNKNOWN,
                    verdict = NcuDeltaVerdict.IMPROVEMENT
                ),
                delta("k", "sm__cycles.avg", 10.0, 10.0, NcuDeltaVerdict.UNCHANGED)
            )
        )

        assertEquals(
            listOf(
                "Kernel,Metric,A,B,Delta,Delta %,Verdict,Direction",
                "k,gpu__time_duration.sum,100.0,120.0,+20.0,+20.0%,Regression,lower is better",
                "k,dram__bytes.sum,100.0,90.0,-10.0,-10.0%,Improvement,unknown",
                "k,sm__cycles.avg,10.0,10.0,0.0,+0.0%,No change,lower is better"
            ),
            csv.trimEnd('\n').lines()
        )
        assertTrue(csv.endsWith("\n"))
    }

    @Test
    fun `columns keep their order even when the table is rendered from a hand built result`() {
        assertEquals(
            listOf("Kernel", "Metric", "A", "B", "Delta", "Delta %", "Verdict", "Direction"),
            NcuComparisonExport.columns
        )
        val row = NcuComparisonExport.rows(result(delta("k", "m", 1.0, 2.0, NcuDeltaVerdict.REGRESSION)))
            .single()
        assertEquals("k", row.kernel)
        assertEquals("m", row.metric)
        assertEquals("1.0", row.baseline)
        assertEquals("2.0", row.candidate)
        assertEquals("+1.0", row.delta)
        assertEquals("+100.0%", row.deltaPercent)
        assertEquals("Regression", row.verdict)
        assertEquals("lower is better", row.direction)
    }

    @Test
    fun `csv quotes commas quotes newlines and keeps unicode readable`() {
        val csv = NcuComparisonExport.toCsv(
            result(
                delta("kernel,with,commas", "metric \"quoted\"", 1.0, 2.0, NcuDeltaVerdict.IMPROVEMENT),
                delta("ядро", "line1\nline2", 3.0, 4.0, NcuDeltaVerdict.REGRESSION),
                delta("k|pipe", "m\twith tab", 5.0, 6.0, NcuDeltaVerdict.UNCHANGED)
            )
        )

        assertTrue(csv.contains("\"kernel,with,commas\",\"metric \"\"quoted\"\"\",1.0,2.0,+1.0,+100.0%,Improvement,lower is better"), csv)
        assertTrue(csv.contains("ядро,\"line1\nline2\",3.0,4.0,+1.0,+33.3%,Regression,lower is better"), csv)
        assertTrue(csv.contains("k|pipe,m\twith tab,5.0,6.0,+1.0,+20.0%,No change,lower is better"), csv)
    }

    @Test
    fun `markdown escapes pipes newlines and backslashes`() {
        val markdown = NcuComparisonExport.toMarkdown(
            result(
                delta("k|pipe", "back\\slash", 1.0, 2.0, NcuDeltaVerdict.IMPROVEMENT),
                delta("k", "line1\nline2", 3.0, 4.0, NcuDeltaVerdict.REGRESSION)
            )
        )

        val lines = markdown.trimEnd('\n').lines()
        assertEquals("| Kernel | Metric | A | B | Delta | Delta % | Verdict | Direction |", lines[5])
        assertEquals("| --- | --- | --- | --- | --- | --- | --- | --- |", lines[6])
        assertTrue(lines.contains("| k\\|pipe | back\\\\slash | 1.0 | 2.0 | +1.0 | +100.0% | Improvement | lower is better |"), markdown)
        assertTrue(lines.contains("| k | line1<br>line2 | 3.0 | 4.0 | +1.0 | +33.3% | Regression | lower is better |"), markdown)
    }

    @Test
    fun `zero baseline keeps the absolute delta and leaves the percentage empty`() {
        val csv = NcuComparisonExport.toCsv(
            result(delta("k", "sm__warps_active.avg.pct_of_peak_sustained_active", 0.0, 5.0, NcuDeltaVerdict.IMPROVEMENT))
        )

        assertEquals(
            "k,sm__warps_active.avg.pct_of_peak_sustained_active,0.0,5.0,+5.0,,Improvement,lower is better",
            csv.trimEnd('\n').lines()[1]
        )
    }

    @Test
    fun `one sided rows keep the missing side and both deltas empty`() {
        val csv = NcuComparisonExport.toCsv(
            result(
                delta("k", "only_in_a", 30.0, null, NcuDeltaVerdict.ONLY_IN_BASELINE),
                delta("k", "only_in_b", null, 40.0, NcuDeltaVerdict.ONLY_IN_CANDIDATE)
            )
        )

        val lines = csv.trimEnd('\n').lines()
        assertTrue(lines.contains("k,only_in_a,30.0,,,,Only in A,lower is better"), lines.toString())
        assertTrue(lines.contains("k,only_in_b,,40.0,,,Only in B,lower is better"), lines.toString())
    }

    @Test
    fun `empty comparison still renders headers and a zero summary`() {
        assertEquals(
            "Kernel,Metric,A,B,Delta,Delta %,Verdict,Direction\n",
            NcuComparisonExport.toCsv(NcuComparisonResult(emptyList()))
        )
        val markdown = NcuComparisonExport.toMarkdown(NcuComparisonResult(emptyList()))
        assertTrue(markdown.contains("- Baseline (A): (not recorded)"), markdown)
        assertTrue(markdown.contains("- Rows: 0"), markdown)
        assertTrue(markdown.contains("- Worst regression: none"), markdown)
    }

    @Test
    fun `summary counts every verdict and names the worst regression`() {
        val compared = NcuComparison.compare(
            baseline = listOf(
                metric("shared", "gpu__time_duration.sum", 100.0, "ns"),
                metric("shared", "sm__warps_active.avg.pct_of_peak_sustained_active", 40.0, "%"),
                metric("shared", "dram__bytes.sum", 10.0, "byte"),
                metric("shared", "baseline_only", 5.0, ""),
                metric("plain", "gpu__time_duration.sum", 7.0, "ns")
            ),
            candidate = listOf(
                metric("shared", "gpu__time_duration.sum", 150.0, "ns"),
                metric("shared", "sm__warps_active.avg.pct_of_peak_sustained_active", 60.0, "%"),
                metric("shared", "dram__bytes.sum", 20.0, "byte"),
                metric("shared", "candidate_only", 9.0, ""),
                metric("plain", "gpu__time_duration.sum", 7.0, "ns")
            ),
            baselineLabel = "a.ncu-rep",
            candidateLabel = "b.ncu-rep"
        )

        assertEquals(
            listOf(
                "Rows: 6",
                "Improvements: 1",
                "Regressions: 1",
                "No change: 1",
                "Change (unknown direction): 1",
                "Only in A: 1",
                "Only in B: 1",
                "Worst regression: shared / gpu__time_duration.sum (+50.0%)"
            ),
            NcuComparisonExport.summaryLines(compared)
        )

        val markdown = NcuComparisonExport.toMarkdown(compared)
        assertTrue(markdown.contains("- Baseline (A): a.ncu-rep"), markdown)
        assertTrue(markdown.contains("- Candidate (B): b.ncu-rep"), markdown)
        assertTrue(markdown.contains("## Summary"), markdown)
        assertTrue(markdown.contains("- Worst regression: shared / gpu__time_duration.sum (+50.0%)"), markdown)
    }

    @Test
    fun `rows follow impact order so exports are deterministic`() {
        val deltas = NcuComparisonExport.rows(
            result(
                delta("k", "tiny", 100.0, 101.0, NcuDeltaVerdict.REGRESSION),
                delta("k", "huge", 100.0, 400.0, NcuDeltaVerdict.REGRESSION),
                delta("k", "middle", 100.0, 150.0, NcuDeltaVerdict.REGRESSION)
            )
        )

        assertEquals(listOf("huge", "middle", "tiny"), deltas.map { it.metric })
    }

    private fun metric(kernel: String?, name: String, value: Double, unit: String) =
        ReportMetric(kernel, name, value, unit)
}
