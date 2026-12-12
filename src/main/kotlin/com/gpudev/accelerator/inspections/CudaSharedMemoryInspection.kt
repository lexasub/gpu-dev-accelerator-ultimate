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
 * Flags `__global__` kernels whose static `__shared__` allocations exceed what the target arch
 * allows per block. When a `ptxas` report is cached for the file its measured static (plus constant
 * dynamic) footprint is authoritative; otherwise the static declarations are analysed. Statically
 * declared shared memory is capped at 48 KiB on every current architecture; larger tiles must be
 * requested dynamically at launch.
 */
class CudaSharedMemoryInspection : LocalInspectionTool() {

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor {
        return object : PsiElementVisitor() {
            override fun visitFile(file: PsiFile) {
                val target = TargetArchitecture.forProject(file.project)
                val parsed = CudaLaunchFacts.parse(file.text)
                val measured = file.virtualFile?.let { PtxasUsageCache.lookupFor(file.project, it, target.cacheArch) }.orEmpty()
                for (finding in CudaLaunchValidationLogic.sharedMemoryFindings(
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

    override fun getDisplayName(): String = "CUDA static shared memory per block"
    override fun getShortName(): String = "CudaSharedMemory"
}
