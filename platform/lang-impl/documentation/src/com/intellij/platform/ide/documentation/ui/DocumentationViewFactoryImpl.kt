// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.documentation.ui

import com.intellij.codeInsight.documentation.DocumentationEditorPane
import com.intellij.lang.documentation.ide.impl.DocumentationBrowser
import com.intellij.lang.documentation.ide.ui.DocumentationComponent
import com.intellij.lang.documentation.ide.ui.DocumentationViewFactory
import com.intellij.model.Pointer
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.documentation.impl.DocumentationRequest
import com.intellij.platform.backend.presentation.TargetPresentation
import com.intellij.platform.compose.swing.composeSwingPanel
import com.intellij.platform.compose.swing.composeSwingPopupContent
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import javax.swing.JComponent

internal class DocumentationViewFactoryImpl : DocumentationViewFactory {
  override fun createToolWindowComponent(
    project: Project,
    browser: DocumentationBrowser,
    parentDisposable: Disposable,
  ): JComponent {
    val findRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    lateinit var component: JComponent
    val dataProvider = documentationDataProvider(browser) { component }
    component = composeSwingPanel(parentDisposable, dataProvider) {
      DocumentationToolWindow(
        browser = browser,
        background = JBUI.CurrentTheme.ToolWindow.background(),
        findRequests = findRequests,
      )
    }
    registerFindAction(component, parentDisposable) { findRequests.tryEmit(Unit) }
    return component
  }

  override fun createComponent(
    project: Project,
    browser: DocumentationBrowser,
    parentDisposable: Disposable,
  ): DocumentationComponent {
    lateinit var component: JComponent
    val dataProvider = documentationDataProvider(browser) { component }
    component = composeSwingPopupContent(parentDisposable, dataProvider) {
      DocumentationToolWindow(browser, background = DocumentationEditorPane.getDefaultBackground(), propagateSizeChanges = true)
    }
    return DocumentationComponentImpl(browser, component)
  }
}

private fun registerFindAction(root: JComponent, parentDisposable: Disposable, onFind: () -> Unit) {
  object : DumbAwareAction() {
    init {
      shortcutSet = ActionUtil.getShortcutSet(IdeActions.ACTION_FIND)
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun actionPerformed(e: AnActionEvent) {
      onFind()
    }
  }.registerCustomShortcutSet(root, parentDisposable)
}

private class DocumentationComponentImpl(
  private val browser: DocumentationBrowser,
  private val component: JComponent,
) : DocumentationComponent {
  override fun getComponent(): JComponent = component

  override fun resetBrowser() {
    browser.resetBrowser()
  }

  override fun resetBrowser(targetPointer: Pointer<out DocumentationTarget>, targetPresentation: TargetPresentation) {
    browser.resetBrowser(DocumentationRequest(targetPointer, targetPresentation))
  }
}
