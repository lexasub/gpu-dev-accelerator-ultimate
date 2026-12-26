package com.gpudev.languages.cuda

import com.intellij.openapi.fileTypes.LanguageFileType
import com.intellij.openapi.util.IconLoader
import javax.swing.Icon

class CudaFileType : LanguageFileType(CudaLanguage) {
    override fun getName(): String = "CUDA"
    override fun getDescription(): String = "CUDA source file"
    override fun getDefaultExtension(): String = "cu"
    override fun getIcon(): Icon = ICON

    companion object {
        val INSTANCE = CudaFileType()
        private val ICON: Icon by lazy {
            IconLoader.getIcon("/icons/cudaFile.svg", CudaFileType::class.java)
        }
    }
}
