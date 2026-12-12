/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.editor

import com.gpudev.accelerator.analysis.CudaLaunchFacts
import com.gpudev.accelerator.analysis.OccupancyInlayLogic
import com.gpudev.accelerator.analysis.PtxasUsageCache
import com.gpudev.accelerator.cuda.CudaLanguage
import com.gpudev.accelerator.tools.TargetArchitecture
import com.intellij.codeInsight.hints.declarative.InlayHintsCollector
import com.intellij.codeInsight.hints.declarative.InlayHintsProvider
import com.intellij.codeInsight.hints.declarative.InlayHintsProviderFactory
import com.intellij.codeInsight.hints.declarative.InlayProviderInfo
import com.intellij.codeInsight.hints.declarative.InlayTreeSink
import com.intellij.codeInsight.hints.declarative.InlineInlayPosition
import com.intellij.codeInsight.hints.declarative.OwnBypassCollector
import com.intellij.lang.Language
import com.intellij.openapi.editor.Editor
import com.intellij.psi.PsiFile

/**
 * Shows the theoretical occupancy next to a `<<<grid, block>>>` launch, computed for the arch of
 * the active toolchain profile.
 *
 * The hint never invents inputs: without constant block dimensions nothing is shown, without a
 * cached `ptxas` measurement or a two-argument `__launch_bounds__` it reads `occupancy needs regs`,
 * and without a sizeable shared-memory footprint it reads `occupancy needs smem size`. Measured
 * facts come from the project [PtxasUsageCache] (filled by an earlier nvcc/`-Xptxas=-v` run), so
 * this provider itself performs no tool execution and no file I/O.
 */
class CudaOccupancyInlayHintsProviderFactory : InlayHintsProviderFactory {

    override fun getProvidersForLanguage(language: Language): List<InlayProviderInfo> =
        if (language.isKindOf(CudaLanguage)) listOf(PROVIDER) else emptyList()

    override fun getSupportedLanguages(): Set<Language> = setOf(CudaLanguage)

    override fun getProviderInfo(language: Language, providerId: String): InlayProviderInfo? =
        PROVIDER.takeIf { language.isKindOf(CudaLanguage) && providerId == OCCUPANCY_PROVIDER_ID }

    private companion object {
        val PROVIDER = InlayProviderInfo(
            provider = CudaOccupancyInlayHintsProvider(),
            providerId = OCCUPANCY_PROVIDER_ID,
            options = emptySet(),
            isEnabledByDefault = true,
            providerName = "CUDA launch occupancy"
        )
    }
}

internal const val OCCUPANCY_PROVIDER_ID = "cuda.launch.occupancy"

class CudaOccupancyInlayHintsProvider : InlayHintsProvider {

    override fun createCollector(file: PsiFile, editor: Editor): InlayHintsCollector? {
        if (!file.language.isKindOf(CudaLanguage)) return null
        return object : OwnBypassCollector {
            override fun collectHintsForFile(file: PsiFile, sink: InlayTreeSink) {
                val target = TargetArchitecture.forProject(file.project)
                val parsed = CudaLaunchFacts.parse(file.text)
                val measured = file.virtualFile?.let { PtxasUsageCache.lookupFor(file.project, it, target.cacheArch) }.orEmpty()
                for (hint in OccupancyInlayLogic.hints(parsed, target.device, measured)) {
                    sink.addPresentation(
                        position = InlineInlayPosition(hint.offset, false, 0),
                        payloads = emptyList(),
                        tooltip = null,
                        hasBackground = false,
                        builder = { text(hint.text) }
                    )
                }
            }
        }
    }
}
