package com.gpudev.accelerator.profiling

/** A normalized profiler metric; source fields are absent for kernel-wide aggregates. */
data class ProfilerMetric(
    val kernelName: String?,
    val metricName: String,
    val value: Double,
    val unit: String,
    val sourceFile: String? = null,
    val sourceLine: Int? = null
)

data class MappedProfilerMetric(
    val metric: ProfilerMetric,
    val sourceLine: Int?,
    val sassOutputLines: List<Int>,
    val ptxOutputLines: List<Int>
)
