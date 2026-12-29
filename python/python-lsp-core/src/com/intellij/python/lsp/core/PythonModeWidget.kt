// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.lsp.core

import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.ListPopup
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.openapi.wm.impl.status.EditorBasedStatusBarPopup
import com.intellij.platform.lsp.api.LspClient
import com.jetbrains.python.PyBundle
import com.jetbrains.python.project.findPyProjectForFile
import kotlinx.coroutines.CoroutineScope

internal class PythonClassicStatusBarWidgetFactory : StatusBarWidgetFactory {
  override fun getId(): String = "PythonClassic"

  override fun getDisplayName(): String = PyBundle.message("python.mode.widget.classic.name")

  override fun isAvailable(project: Project): Boolean = SwitchPythonModeAction.isClassicMode()

  override fun createWidget(project: Project, scope: CoroutineScope): StatusBarWidget =
    object : PythonModeWidget(project, scope, this) {
      override fun stateFor(client: LspClient?, version: String?): WidgetState =
        WidgetState(PyBundle.message("python.mode.widget.classic.tooltip"), displayName, true)
    }
}

abstract class PythonModeWidget protected constructor(
  project: Project,
  scope: CoroutineScope,
  private val factory: StatusBarWidgetFactory,
) : EditorBasedStatusBarPopup(project, false, scope) {
  override fun ID(): String = factory.id

  override fun createInstance(project: Project): StatusBarWidget = factory.createWidget(project, scope)

  override fun updateForDocument(document: Document?) {}

  protected open fun clientFor(file: VirtualFile): LspClient? = null

  protected abstract fun stateFor(client: LspClient?, version: String? = null): WidgetState

  protected open fun addServerActions(actions: DefaultActionGroup, client: LspClient?) {}

  override fun getWidgetState(file: VirtualFile?): WidgetState {
    if (file == null || !isPythonFile(file, notebookSupported = true)) return WidgetState.HIDDEN
    val client = clientFor(file)
    if (client == null && project.findPyProjectForFile(file) == null) return WidgetState.HIDDEN
    return stateFor(client)
  }

  public override fun createPopup(context: DataContext): ListPopup? {
    val file = getSelectedFile() ?: return null
    val client = clientFor(file)
    val actions = DefaultActionGroup()
    addServerActions(actions, client)
    SwitchPythonModeAction.create()?.let {
      if (actions.childrenCount > 0) actions.addSeparator()
      actions.add(it)
    }
    val title = stateFor(client, client?.initializeResult?.serverInfo?.version).toolTip
    return JBPopupFactory.getInstance().createActionGroupPopup(
      title, actions, context, JBPopupFactory.ActionSelectionAid.SPEEDSEARCH, false,
    )
  }
}
