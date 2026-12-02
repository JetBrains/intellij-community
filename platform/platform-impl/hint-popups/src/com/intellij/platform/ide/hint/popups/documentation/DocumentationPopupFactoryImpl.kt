// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.hint.popups.documentation

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import com.intellij.lang.documentation.ide.actions.DOCUMENTATION_POPUP
import com.intellij.lang.documentation.ide.impl.DocumentationBrowser
import com.intellij.lang.documentation.ide.ui.DocumentationPopupFactory
import com.intellij.lang.documentation.ide.ui.PopupContent
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.project.Project
import com.intellij.platform.compose.swing.composeSwingPopupContent
import com.intellij.platform.ide.documentation.ui.documentationDataProvider
import com.intellij.ui.popup.AbstractPopup
import javax.swing.JComponent

internal class DocumentationPopupFactoryImpl : DocumentationPopupFactory {
  override fun createContent(
    parent: Disposable,
    project: Project,
    browser: DocumentationBrowser,
    skipEmptyContent: Boolean,
    onVerticalScroll: (Int) -> Unit,
    isManuallyResized: () -> Boolean,
    onRestoreSize: () -> Unit,
    onOpenInToolWindow: () -> Unit,
  ): PopupContent {
    val popup = mutableStateOf<AbstractPopup?>(null)
    lateinit var root: JComponent
    root = composeSwingPopupContent(parent, documentationPopupDataProvider(browser, popup) { root }) {
      DocumentationPopup(
        project = project,
        browser = browser,
        popup = popup.value,
        skipEmptyContent = skipEmptyContent,
        isManuallyResized = isManuallyResized,
        onVerticalScroll = onVerticalScroll,
        onRestoreSize = onRestoreSize,
        onOpenInToolWindow = onOpenInToolWindow,
      )
    }
    return AttachablePopupContent(root, popup)
  }
}

internal fun documentationPopupDataProvider(
  browser: DocumentationBrowser,
  popup: MutableState<AbstractPopup?>,
  root: () -> JComponent,
): UiDataProvider {
  val base = documentationDataProvider(browser, root)
  return UiDataProvider { sink ->
    popup.value?.let { sink[DOCUMENTATION_POPUP] = it }
    sink.uiDataSnapshot(base)
  }
}

internal class AttachablePopupContent(
  override val component: JComponent,
  private val popup: MutableState<AbstractPopup?>,
) : PopupContent {
  override fun attach(popup: AbstractPopup) {
    this.popup.value = popup
  }
}
