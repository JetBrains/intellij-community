// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.documentation.ide.ui

import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.util.NlsContexts
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import java.awt.Color
import java.awt.Component
import java.awt.Rectangle
import java.awt.event.MouseWheelListener
import javax.swing.Icon
import javax.swing.JComponent

@ApiStatus.Internal
class DocumentationPopupParameters(
  val editorPane: JComponent,
  val toolbarActions: ActionGroup,
  val dataProvider: UiDataProvider?,
  val mouseWheelListener: MouseWheelListener,
  val editorPanePreferredWidth: () -> Int,
  val editorPanePreferredHeight: (width: Int) -> Int,
  val definitionToggleCenterY: (target: Component) -> Int?,
  val definitionToggleBounds: () -> Rectangle?,
  val definitionFadeBounds: () -> Rectangle?,
  val onDefinitionToggle: () -> Unit,
  val onPageChange: (Int) -> Unit,
)

@ApiStatus.Internal
interface DocumentationPopupModel {
  val parameters: DocumentationPopupParameters
  var pageIndex: Int
  var pageCount: Int
  var background: Color
  var toolbarVisible: Boolean
  var jointHover: Boolean
  var locationText: @NlsContexts.Label String?
  var locationIcon: Icon?
  var locationVisible: Boolean
  var bottomPadding: Int
  var contentRevision: Int
  var definitionToggle: DefinitionToggle?
  var onVerticalScroll: ((Int) -> Unit)?

  fun invalidateOverlayPlacement()
}

@ApiStatus.Internal
data class DefinitionToggle(val text: @Nls String, val icon: Icon, val expanded: Boolean)

@ApiStatus.Internal
interface DocumentationPopupComponentFactory {
  fun createModel(parameters: DocumentationPopupParameters): DocumentationPopupModel

  fun createComponent(parentDisposable: Disposable, model: DocumentationPopupModel): JComponent

  companion object {
    @JvmStatic
    fun getInstance(): DocumentationPopupComponentFactory = ApplicationManager.getApplication().service()

    @JvmStatic
    fun getInstanceOrNull(): DocumentationPopupComponentFactory? = ApplicationManager.getApplication().serviceOrNull()
  }
}
