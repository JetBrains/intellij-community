// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl

import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.editor.state.StateLayout
import com.intellij.openapi.editor.state.StateSnapshot
import org.jetbrains.annotations.ApiStatus
import java.awt.Color
import kotlin.reflect.KProperty

/**
 * The values of one [EditorState] at one moment: the snapshot of the state. [EditorImpl.getStateSnapshot] gives the
 * current snapshot.
 *
 * The accessors give the values that the paint and the view read. A read needs no lock, and it computes nothing. An
 * accessor with the name of an [EditorImpl] getter gives the value of that getter.
 */
@ApiStatus.Internal
class EditorStateSnapshot internal constructor(
  layout: StateLayout,
  values: Array<Any?>,
  overrides: Array<Any?>,
) : StateSnapshot(layout, values, overrides) {
  fun isInsertMode(): Boolean = booleanAt(Index.insertMode)
  fun isOneLineMode(): Boolean = booleanAt(Index.oneLineMode)
  fun isRendererMode(): Boolean = booleanAt(Index.rendererMode)
  fun useEditorAntialiasing(): Boolean = booleanAt(Index.antialiasingUsed)
  fun getVerticalScrollbarOrientation(): Int = intAt(Index.verticalScrollbarOrientation)
  fun isMirrored(): Boolean = getVerticalScrollbarOrientation() != EditorEx.VERTICAL_SCROLLBAR_RIGHT
  fun isRightAligned(): Boolean = intAt(Index.horizontalTextAlignment) == EditorImpl.TEXT_ALIGNMENT_RIGHT
  fun getPlaceholder(): CharSequence? = valueAt(Index.placeholder) as CharSequence?
  fun getShowPlaceholderWhenFocused(): Boolean = booleanAt(Index.placeholderShownWhenFocused)

  /**
   * The placeholder attributes of the state itself, not a copy. A caller must not change them.
   */
  fun getPlaceholderAttributes(): TextAttributes? = valueAt(Index.placeholderAttributes) as TextAttributes?

  /**
   * The background that [EditorImpl.setBackgroundColor] forces, or `null` when the editor uses the background of its
   * colors scheme.
   */
  fun getForcedBackground(): Color? = valueAt(Index.forcedBackground) as Color?

  /**
   * Whether the editor paints its selection only while it has the input focus. [EditorImpl.isPaintSelection] adds the
   * focus to this value.
   */
  fun isSelectionPaintedOnlyWithFocus(): Boolean = isOneLineMode() && !booleanAt(Index.selectionPaintForced)

  /**
   * Whether the soft wraps skip the default calculation of a wrap position.
   */
  fun isDefaultSoftWrapsCalculationDisabled(): Boolean = booleanAt(Index.defaultSoftWrapsCalculationDisabled)

  private fun booleanAt(index: Int): Boolean {
    return valueAt(index) as Boolean
  }

  private fun intAt(index: Int): Int {
    return valueAt(index) as Int
  }

  /**
   * The position of each value in [EditorState]. The JVM creates this object at the first accessor call. A state has
   * frozen its properties then, so their positions are known.
   */
  private object Index {
    val insertMode: Int = indexOf(EditorState::isInsertMode)
    val oneLineMode: Int = indexOf(EditorState::isOneLineMode)
    val rendererMode: Int = indexOf(EditorState::isRendererMode)
    val antialiasingUsed: Int = indexOf(EditorState::isUseAntialiasing)
    val verticalScrollbarOrientation: Int = indexOf(EditorState::verticalScrollBarOrientation)
    val selectionPaintForced: Int = indexOf(EditorState::isPaintSelection)
    val horizontalTextAlignment: Int = indexOf(EditorState::horizontalTextAlignment)
    val forcedBackground: Int = indexOf(EditorState::myForcedBackground)
    val placeholder: Int = indexOf(EditorState::myPlaceholderText)
    val placeholderAttributes: Int = indexOf(EditorState::myPlaceholderAttributes)
    val placeholderShownWhenFocused: Int = indexOf(EditorState::myShowPlaceholderWhenFocused)
    val defaultSoftWrapsCalculationDisabled: Int = indexOf(EditorState::disableDefaultSoftWrapsCalculation)

    private fun indexOf(property: KProperty<*>): Int {
      return StateLayout.indexOf(EditorState::class.java, property)
    }
  }
}
