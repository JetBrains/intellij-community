// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.documentation.ide.ui

import com.intellij.lang.documentation.ide.impl.DocumentationBrowser
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.ui.popup.AbstractPopup
import org.jetbrains.annotations.ApiStatus
import javax.swing.JComponent

@ApiStatus.Internal
interface PopupContent {
  val component: JComponent

  fun attach(popup: AbstractPopup)
}

@ApiStatus.Internal
interface DocumentationPopupFactory {
  fun createContent(
    parent: Disposable,
    project: Project,
    browser: DocumentationBrowser,
    skipEmptyContent: Boolean,
    onVerticalScroll: (Int) -> Unit,
    isManuallyResized: () -> Boolean,
    onRestoreSize: () -> Unit,
    onOpenInToolWindow: () -> Unit,
  ): PopupContent

  companion object {
    @JvmStatic
    fun getInstance(): DocumentationPopupFactory = ApplicationManager.getApplication().service()
  }
}
