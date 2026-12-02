// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor

import com.intellij.codeInsight.hint.LineTooltipRenderer
import com.intellij.lang.documentation.ide.impl.DocumentationBrowser
import com.intellij.lang.documentation.ide.ui.PopupContent
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
interface HoverPopupComponentFactory {
  fun createComponent(
    parentDisposable: Disposable,
    editor: Editor,
    diagnostics: List<LineTooltipRenderer>,
    documentation: DocumentationBrowser?,
    jointHover: Boolean,
    requestFocus: Boolean,
    onDismiss: Runnable,
    onOpenInToolWindow: Runnable,
  ): PopupContent?

  companion object {
    @JvmStatic
    fun getInstance(): HoverPopupComponentFactory = ApplicationManager.getApplication().service()
  }
}
