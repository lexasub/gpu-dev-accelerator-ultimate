/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.inspections

import com.gpudev.accelerator.analysis.CudaLaunchFacts
import com.gpudev.accelerator.analysis.CudaLaunchValidationLogic
import com.gpudev.accelerator.tools.TargetArchitecture
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElementVisitor
import com.intellij.psi.PsiFile

/**
 * Flags launch block sizes that are impossible or wasteful on the arch configured in the active
 * toolchain profile: zero threads, more threads than the device allows, and block sizes that are
 * not a multiple of the warp size. Only constant-evaluable block arguments are reported.
 */
class CudaBlockSizeInspection : LocalInspectionTool() {

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor {
        return object : PsiElementVisitor() {
            override fun visitFile(file: PsiFile) {
                val target = TargetArchitecture.forProject(file.project)
                val parsed = CudaLaunchFacts.parse(file.text)
                for (finding in CudaLaunchValidationLogic.blockSizeFindings(parsed, target.device, target.arch)) {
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

    override fun getDisplayName(): String = "CUDA launch block size"
    override fun getShortName(): String = "CudaBlockSize"
}

internal fun CudaLaunchValidationLogic.Severity.toHighlight(): ProblemHighlightType =
    when (this) {
        CudaLaunchValidationLogic.Severity.WARNING -> ProblemHighlightType.WARNING
        CudaLaunchValidationLogic.Severity.WEAK_WARNING -> ProblemHighlightType.WEAK_WARNING
    }
