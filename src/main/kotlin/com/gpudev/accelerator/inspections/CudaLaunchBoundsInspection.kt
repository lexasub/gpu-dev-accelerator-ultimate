/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.inspections

import com.gpudev.accelerator.analysis.CudaLaunchFacts
import com.gpudev.accelerator.analysis.CudaLaunchValidationLogic
import com.gpudev.accelerator.analysis.PtxasUsageCache
import com.gpudev.accelerator.tools.TargetArchitecture
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElementVisitor
import com.intellij.psi.PsiFile

/**
 * Checks launch configurations against the kernel's own `__launch_bounds__`.
 *
 * A block with more threads than the declared maximum would be rejected when launched; with a
 * cached `ptxas` report, a register count above `registersPerSm / (maxThreads * minBlocks)` means
 * the declared blocks per SM cannot fit. Both checks need constant-evaluable values, so a launch
 * with a runtime block size or macro-only bounds stays silent.
 */
class CudaLaunchBoundsInspection : LocalInspectionTool() {

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor {
        return object : PsiElementVisitor() {
            override fun visitFile(file: PsiFile) {
                val target = TargetArchitecture.forProject(file.project)
                val parsed = CudaLaunchFacts.parse(file.text)
                val measured = file.virtualFile
                    ?.let { PtxasUsageCache.lookupFor(file.project, it, target.cacheArch) }
                    .orEmpty()
                for (finding in CudaLaunchValidationLogic.launchBoundsFindings(
                    parsed,
                    target.device,
                    target.arch,
                    measured
                )) {
                    holder.registerProblem(
                        file,
                        finding.message,
                        finding.severity.toHighlight(),
                        TextRange(finding.startOffset, finding.endOffset)
                    )
                }
            }
        }
    }

    override fun getDisplayName(): String = "CUDA __launch_bounds__ vs launch"
    override fun getShortName(): String = "CudaLaunchBounds"
}
