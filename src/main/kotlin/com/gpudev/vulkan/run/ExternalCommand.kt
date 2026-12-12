/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.vulkan.run

import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.components.JBTextField
import com.intellij.util.execution.ParametersListUtil
import com.intellij.util.ui.FormBuilder
import java.io.File

/** A user-supplied program invocation, independent of any toolchain backend. */
internal data class ExternalCommand(
    val executable: String,
    val arguments: List<String> = emptyList(),
    val workingDirectory: String? = null
) {
    /** The argv handed to the toolchain; a blank executable produces an empty argv. */
    val argv: List<String> get() = if (executable.isBlank()) emptyList() else listOf(executable) + arguments

    /** Directory as a [File], or `null` when the field is blank. */
    val workDirFile: File?
        get() = workingDirectory?.trim()?.takeIf(String::isNotEmpty)?.let(::File)
}

/**
 * Remembers the last executable/arguments/working directory for one action, per project.
 *
 * The values are UI state only: they never stand in for the command that actually ran, which the
 * GPU console records separately through `ExecutedCommandReporter`.
 */
internal class ExternalCommandMemory(private val project: Project, private val prefix: String) {

    fun load(): ExternalCommand {
        val properties = PropertiesComponent.getInstance(project)
        return ExternalCommand(
            executable = properties.getValue(key(EXECUTABLE)).orEmpty(),
            arguments = ParametersListUtil.parse(properties.getValue(key(ARGUMENTS)).orEmpty()),
            workingDirectory = properties.getValue(key(WORKING_DIRECTORY))?.takeIf(String::isNotBlank)
        )
    }

    fun save(command: ExternalCommand) {
        val properties = PropertiesComponent.getInstance(project)
        properties.setValue(key(EXECUTABLE), command.executable)
        properties.setValue(key(ARGUMENTS), ParametersListUtil.join(command.arguments))
        properties.setValue(key(WORKING_DIRECTORY), command.workingDirectory.orEmpty())
    }

    private fun key(name: String): String = "$prefix.$name"

    private companion object {
        const val EXECUTABLE = "executable"
        const val ARGUMENTS = "arguments"
        const val WORKING_DIRECTORY = "workingDirectory"
    }
}

/**
 * The executable/arguments/working-directory triple shared by the validation and RenderDoc
 * dialogs. It supplies the widgets and validation; each dialog owns its own [DialogWrapper] and
 * adds the action-specific options below these fields.
 */
internal class ExternalCommandForm(
    private val project: Project,
    private val memory: ExternalCommandMemory,
    private val defaultWorkingDirectory: String,
    private val checkLocalFiles: Boolean
) {
    val executableField = TextFieldWithBrowseButton()
    val argumentsField = JBTextField()
    val workingDirectoryField = TextFieldWithBrowseButton()

    init {
        val saved = memory.load()
        executableField.text = saved.executable
        argumentsField.text = ParametersListUtil.join(saved.arguments)
        workingDirectoryField.text = saved.workingDirectory ?: defaultWorkingDirectory
        executableField.addBrowseFolderListener(
            "Select Executable",
            "The program to launch",
            project,
            FileChooserDescriptorFactory.createSingleFileNoJarsDescriptor()
        )
        workingDirectoryField.addBrowseFolderListener(
            "Select Working Directory",
            "Programs with relative paths are resolved from here",
            project,
            FileChooserDescriptorFactory.createSingleFolderDescriptor()
        )
        argumentsField.emptyText.text = "Program arguments, parsed like a shell command line"
    }

    fun addFields(builder: FormBuilder): FormBuilder = builder
        .addLabeledComponent("Executable:", executableField)
        .addLabeledComponent("Arguments:", argumentsField)
        .addLabeledComponent("Working directory:", workingDirectoryField)

    fun read(): ExternalCommand = ExternalCommand(
        executable = executableField.text.trim(),
        arguments = if (argumentsField.text.isBlank()) {
            emptyList()
        } else {
            ParametersListUtil.parse(argumentsField.text).filter(String::isNotBlank)
        },
        workingDirectory = workingDirectoryField.text.trim().takeIf(String::isNotEmpty)
    )

    fun validate(): ValidationInfo? {
        val executable = executableField.text.trim()
        if (executable.isEmpty()) return ValidationInfo("Choose the program to launch", executableField)
        if (checkLocalFiles && looksLikePath(executable) && !File(executable).isFile) {
            return ValidationInfo("Program not found: $executable", executableField)
        }
        val directory = workingDirectoryField.text.trim()
        if (checkLocalFiles && directory.isNotEmpty() && missingDirectory(directory)) {
            return ValidationInfo("Working directory not found: $directory", workingDirectoryField)
        }
        return null
    }

    fun save() = memory.save(read())

    private fun missingDirectory(value: String): Boolean = looksLikePath(value) && !File(value).isDirectory

    private fun looksLikePath(value: String): Boolean = value.contains('/') || value.contains('\\')
}
