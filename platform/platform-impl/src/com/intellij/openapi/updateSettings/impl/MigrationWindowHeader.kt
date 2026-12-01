// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.updateSettings.impl

import com.intellij.openapi.wm.impl.IdeFrameDecorator
import com.intellij.openapi.wm.impl.customFrameDecorations.header.CustomFrameDialogContent
import com.intellij.openapi.wm.impl.customFrameDecorations.header.CustomHeader
import org.jetbrains.annotations.ApiStatus
import javax.swing.JComponent
import javax.swing.JDialog

/**
 * Gives a plain [dialog] the title bar of the runtime, as `DialogWrapperPeerImpl` does for a platform dialog, and returns `true`.
 * Returns `false` and changes nothing when the platform keeps the native title bar of a dialog.
 * Call it before the dialog is displayable, and after its content pane is set.
 */
@ApiStatus.Internal
fun installDialogCustomHeader(dialog: JDialog): Boolean {
  if (!IdeFrameDecorator.isCustomDecorationActive()) {
    return false
  }
  val content = dialog.contentPane as? JComponent ?: return false
  val holder = CustomFrameDialogContent.getCustomContentHolder(dialog, content, isForDockContainerProvider = false)
  CustomHeader.enableCustomHeader(dialog)
  dialog.contentPane = holder
  return true
}
