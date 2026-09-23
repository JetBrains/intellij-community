// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor

import com.intellij.codeInsight.hint.LineTooltipRenderer
import com.intellij.lang.documentation.ide.ui.DocumentationPopupModel
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.serviceOrNull
import org.jetbrains.annotations.ApiStatus
import javax.swing.JComponent

@ApiStatus.Internal
interface HoverPopupComponentFactory {
  fun createComponent(
    parentDisposable: Disposable,
    editor: Editor,
    diagnostics: List<LineTooltipRenderer>,
    documentation: DocumentationPopupModel?,
    requestFocus: Boolean,
    onDismiss: Runnable,
  ): JComponent?

  companion object {
    @JvmStatic
    fun getInstanceOrNull(): HoverPopupComponentFactory? = ApplicationManager.getApplication().serviceOrNull()
  }
}
