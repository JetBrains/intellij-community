// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.searchEverywhere.presentations

import com.intellij.platform.searchEverywhere.SeExtendedInfo
import com.intellij.platform.searchEverywhere.SeUiInspectorInfo
import kotlinx.serialization.Serializable
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Experimental
@Serializable
sealed interface SeItemPresentation {
  val text: String
  val extendedInfo: SeExtendedInfo? get() = null
  val uiInspectorInfo: SeUiInspectorInfo? get() = null
  val isMultiSelectionSupported: Boolean

  /**
   * Returns `true` when [other] presents the same item.
   * The comparison ignores a part that can change while the item stays the same, such as a shortcut or the enabled state.
   */
  @ApiStatus.Internal
  fun contentEquals(other: SeItemPresentation?): Boolean {
    if (other == null) return false
    return text == other.text &&
           extendedInfo == other.extendedInfo &&
           uiInspectorInfo == other.uiInspectorInfo
  }
}
