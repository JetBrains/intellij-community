// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.requirements.widget

import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorOpenRequest
import com.intellij.openapi.fileEditor.TextEditor
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.name
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.IconWidgetPresentation
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.openapi.wm.WidgetPresentation
import com.intellij.openapi.wm.WidgetPresentationDataContext
import com.intellij.openapi.wm.WidgetPresentationFactory
import com.intellij.python.pyproject.model.evolution.EvoPyProjectModel
import com.intellij.python.pyproject.model.evolution.findEvoPyProject
import com.intellij.python.pyproject.model.evolution.findMainEvoPyProject
import com.jetbrains.python.packaging.management.PythonPackageManager
import com.jetbrains.python.requirements.PyDependenciesFile
import com.jetbrains.python.requirements.PyRequirementsBundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import java.awt.event.MouseEvent
import javax.swing.Icon

private const val ID: String = "pythonDependenciesFileWidget"

internal class PyDependenciesFileStatusBarWidgetFactory : StatusBarWidgetFactory, WidgetPresentationFactory {
  override fun getId(): String = ID

  override fun getDisplayName(): String = PyRequirementsBundle.message("python.requirements.dependencies.file.widget.display.name")

  override fun createPresentation(context: WidgetPresentationDataContext, scope: CoroutineScope): WidgetPresentation {
    return PyDependenciesFileWidget(context)
  }
}

private class PyDependenciesFileWidget(private val context: WidgetPresentationDataContext) : IconWidgetPresentation {
  @Volatile
  private var currentState: State? = null

  private data class State(val project: Project, val pyProject: PyProject, val file: PyDependenciesFile)

  override fun icon(): Flow<Icon?> {
    @OptIn(ExperimentalCoroutinesApi::class)
    return context.currentFileEditor.flatMapLatest { fileEditor ->
      val target = targetProject(fileEditor) ?: return@flatMapLatest flowOf(null)
      EvoPyProjectModel.getInstance(target).snapshotFlow()
        .mapLatest<_, State?> { computeState(target, fileEditor) }
        // the state of the previous project must not answer the tooltip or the click until the first state of this one
        .onStart { if (currentState?.project !== target) emit(null) }
    }.map { state ->
      currentState = state
      state?.file?.icon
    }
  }

  /**
   * The project the widget speaks for: the project of [fileEditor], or the project of the widget when no text editor is
   * current. `null` when that project is disposed.
   *
   * The frame of a JetBrains Light workspace belongs to the host project, and the editor belongs to a member project.
   * The widget so does not use the project of the status bar when an editor is current.
   */
  private fun targetProject(fileEditor: FileEditor?): Project? {
    val target = (fileEditor as? TextEditor)?.editor?.project ?: context.project
    return target.takeUnless { it.isDisposed }
  }

  override suspend fun getTooltipText(): String? {
    val state = currentState?.takeIf { it.project === targetProject(context.currentFileEditor.value) } ?: return null
    return PyRequirementsBundle.message("python.requirements.dependencies.file.widget.tooltip.with.module",
                                        state.pyProject.name,
                                        state.file.virtualFile.name)
  }

  override fun getClickConsumer(): (MouseEvent) -> Unit = {
    currentState?.takeIf { it.project === targetProject(context.currentFileEditor.value) }?.let { state ->
      FileEditorManager.getInstance(state.project).requestOpenFile(state.file.virtualFile, FileEditorOpenRequest.withFocus(true))
    }
  }

  private suspend fun computeState(target: Project, fileEditor: FileEditor?): State? {
    val virtualFile = fileEditor?.file
    val evoPyProject = (if (virtualFile == null) target.findMainEvoPyProject() else target.findEvoPyProject(virtualFile)) ?: return null
    val interpreter = evoPyProject.interpreter ?: return null
    val packageManager = PythonPackageManager.forPythonInterpreter(interpreter)
    val depFile = packageManager.getRootDependenciesFile() ?: return null
    return State(target, evoPyProject.pyProject, depFile)
  }
}
