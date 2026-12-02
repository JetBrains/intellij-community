// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace

import com.intellij.openapi.fileEditor.impl.EditorWindow
import org.jetbrains.annotations.ApiStatus

/**
 * The place of the tab of an open. Only the workspace manager reads a place.
 *
 * [EditorWindow.tabPlace] gives the place of a window. [inputEventTabPlace] gives the place that the current input event
 * names.
 */
@ApiStatus.Internal
sealed interface EditorTabPlace {
  /** The workspace manager chooses the window: the window of an open tab with `reuseOpen`, else the current window. */
  data object Default : EditorTabPlace

  /** The window on the right of the current window. The open splits the current window when no such window exists. */
  data object RightSplit : EditorTabPlace

  /** A new editor window. [singleEditor]: the window shows one editor and no tab row. */
  data class NewWindow(val singleEditor: Boolean) : EditorTabPlace
}
