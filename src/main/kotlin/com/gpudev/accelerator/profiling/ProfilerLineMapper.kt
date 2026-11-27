package com.gpudev.accelerator.profiling

import com.gpudev.accelerator.cuda.ptx.SourceLineReference
import com.gpudev.accelerator.cuda.ptx.SourcePathMatcher

/** Maps normalized profiler source records to the active source and its generated assembly rows. */
object ProfilerLineMapper {
    fun map(
        sourcePath: String,
        metrics: List<ProfilerMetric>,
        sassReferences: List<SourceLineReference>,
        ptxReferences: List<SourceLineReference>,
        remoteToLocalPath: (String) -> String? = { null }
    ): List<MappedProfilerMetric> {
        val candidateFiles = buildList {
            metrics.mapNotNullTo(this) { it.sourceFile }
            sassReferences.mapTo(this) { it.sourceFile }
            ptxReferences.mapTo(this) { it.sourceFile }
        }
        val matchedFiles = SourcePathMatcher.matchingSourceFiles(candidateFiles, sourcePath, remoteToLocalPath)
        val sassLines = sassReferences
            .filter { it.sourceFile in matchedFiles && it.functionName != null }
            .groupBy { it.functionName to it.sourceLine }
            .mapValues { (_, refs) -> refs.map(SourceLineReference::outputLine).distinct().sorted() }
        val ptxLines = ptxReferences
            .filter { it.sourceFile in matchedFiles && it.functionName != null }
            .groupBy { it.functionName to it.sourceLine }
            .mapValues { (_, refs) -> refs.map(SourceLineReference::outputLine).distinct().sorted() }

        return metrics.map { metric ->
            val sourceLine = metric.sourceLine
                ?.takeIf { it > 0 && metric.sourceFile in matchedFiles }
            val functionName = metric.kernelName?.takeIf(String::isNotBlank)
            MappedProfilerMetric(
                metric = metric,
                sourceLine = sourceLine,
                sassOutputLines = if (sourceLine != null && functionName != null) {
                    sassLines[functionName to sourceLine].orEmpty()
                } else {
                    emptyList()
                },
                ptxOutputLines = if (sourceLine != null && functionName != null) {
                    ptxLines[functionName to sourceLine].orEmpty()
                } else {
                    emptyList()
                }
            )
        }
    }
}
