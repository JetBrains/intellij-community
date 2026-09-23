// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hint

import com.intellij.ide.TooltipEvent
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.util.NlsContexts
import com.intellij.ui.HintHint
import com.intellij.ui.LightweightHint
import org.jetbrains.annotations.ApiStatus
import java.awt.Point
import javax.swing.JComponent

@ApiStatus.Internal
interface LineTooltipHintFactory {
  fun createHint(
    renderer: LineTooltipRenderer,
    content: TooltipContent,
    expanded: Boolean,
    editor: Editor,
    point: Point,
    alignToRight: Boolean,
    hintHint: HintHint,
    canAutoHide: (TooltipEvent) -> Boolean,
  ): LightweightHint

  fun createTooltipText(parentDisposable: Disposable, html: @NlsContexts.Tooltip String): JComponent

  companion object {
    @JvmStatic
    fun getInstance(): LineTooltipHintFactory = ApplicationManager.getApplication().service()
  }
}
