package com.gpudev.accelerator.profiling

/** Shared five-column projection used by profiler metric tables. */
object ProfilerMetricTableProjection {
    private val columns = listOf("Kernel", "Metric", "Value", "Unit", "Source line")

    val columnCount: Int
        get() = columns.size

    fun columnName(index: Int): String = columns[index]

    fun valueAt(metric: ProfilerMetric, sourceLine: Int?, column: Int): Any = when (column) {
        0 -> metric.kernelName.orEmpty()
        1 -> metric.metricName
        2 -> metric.value
        3 -> metric.unit
        4 -> sourceLine?.toString().orEmpty()
        else -> throw IndexOutOfBoundsException("Unknown profiler metric column: $column")
    }
}
