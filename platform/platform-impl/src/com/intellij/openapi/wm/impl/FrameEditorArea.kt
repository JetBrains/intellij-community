// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl

import com.intellij.toolWindow.ToolWindowPane
import com.intellij.util.concurrency.annotations.RequiresEdt
import javax.swing.JComponent

/**
 * The editor area of a project frame: the editors of the frame owner. The tree of the workspace holds the tabs of each
 * project of the frame.
 *
 * EDT only.
 */
internal class FrameEditorArea(private val pane: ToolWindowPane) {
  /** Puts the editors of the frame owner into the frame. */
  @RequiresEdt
  fun setOwnerEditors(editors: JComponent) {
    pane.setDocumentComponent(editors)
  }
}
