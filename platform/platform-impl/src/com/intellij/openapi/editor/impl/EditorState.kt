// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.editor.state.ObservableState
import com.intellij.openapi.editor.state.StateLayout
import org.jetbrains.annotations.ApiStatus
import java.awt.Color
import javax.swing.border.Border

@ApiStatus.Experimental
@ApiStatus.Internal
class EditorState internal constructor() : ObservableState() {
  @Suppress("ConstPropertyName")
  companion object {
    // for compatibility with Java
    const val isInsertModePropertyName: String = "isInsertMode"
    const val isColumnModePropertyName: String = "isColumnMode"
    const val isOneLineModePropertyName: String = "isOneLineMode"
    const val isEmbeddedIntoDialogWrapperPropertyName: String = "isEmbeddedIntoDialogWrapper"
    const val verticalScrollBarOrientationPropertyName: String = "verticalScrollBarOrientation"
    const val isStickySelectionPropertyName: String = "isStickySelection"
    const val myBorderPropertyName: String = "myBorder"
    const val myPlaceholderTextPropertyName: String = "myPlaceholderText"
    const val myPlaceholderAttributesPropertyName: String = "myPlaceholderAttributes"
    const val myShowPlaceholderWhenFocusedPropertyName: String = "myShowPlaceholderWhenFocused"
  }

  // modes
  var isViewer: Boolean by property(false)
  var isInsertMode: Boolean by property(true)
  var isColumnMode: Boolean by property(false)
  var isOneLineMode: Boolean by property(false)
  var isRendererMode: Boolean by property(false)

  var isEmbeddedIntoDialogWrapper: Boolean by property(false)

  // actions
  var contextMenuGroupId: String? by property(IdeActions.GROUP_BASIC_EDITOR_POPUP)

  // rendering
  var isUseAntialiasing: Boolean by property(true)

  // scrollbars
  var verticalScrollBarOrientation: Int by property(EditorEx.VERTICAL_SCROLLBAR_RIGHT)
  var isScrollToCaret: Boolean by property(true)

  // selection
  var isPaintSelection: Boolean by property(false)
  var isStickySelection: Boolean by property(false)

  // text
  var horizontalTextAlignment: Int by property(EditorImpl.TEXT_ALIGNMENT_LEFT)

  var myForcedBackground: Color? by property(null)
  var myBorder: Border? by property(null)

  var myPlaceholderText: CharSequence? by property(null)
  var myPlaceholderAttributes: TextAttributes? by property(null)
  var myShowPlaceholderWhenFocused: Boolean by property(false)

  // leading spaces
  var disableDefaultSoftWrapsCalculation: Boolean by property(false)

  /**
   * The current values, with the accessors of [EditorStateSnapshot].
   */
  override fun getSnapshot(): EditorStateSnapshot {
    return super.getSnapshot() as EditorStateSnapshot
  }

  override fun createSnapshot(layout: StateLayout, values: Array<Any?>, overrides: Array<Any?>): EditorStateSnapshot {
    return EditorStateSnapshot(layout, values, overrides)
  }
}
