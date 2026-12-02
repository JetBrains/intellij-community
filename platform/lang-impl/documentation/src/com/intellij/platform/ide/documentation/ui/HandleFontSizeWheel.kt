// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.documentation.ui

import com.intellij.openapi.editor.ex.EditorSettingsExternalizable
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.options.FontSize
import com.intellij.ui.FontSizeModel
import org.jetbrains.annotations.ApiStatus
import java.awt.event.MouseWheelEvent
import kotlin.math.abs

@ApiStatus.Internal
fun handleFontSizeWheel(model: FontSizeModel<FontSize>, e: MouseWheelEvent) {
  if (!EditorSettingsExternalizable.getInstance().isWheelFontChangeEnabled || !EditorUtil.isChangeFontSize(e)) {
    return
  }
  val rotation = e.wheelRotation
  if (rotation == 0) {
    return
  }
  var newFontSize = model.value
  val increase = rotation <= 0
  repeat(abs(rotation)) {
    newFontSize = if (increase) {
      newFontSize.larger()
    }
    else {
      newFontSize.smaller()
    }
  }
  model.value = newFontSize
}
