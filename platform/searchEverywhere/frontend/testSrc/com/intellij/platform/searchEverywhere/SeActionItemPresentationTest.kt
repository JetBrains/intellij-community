// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.searchEverywhere

import com.intellij.platform.searchEverywhere.presentations.SeActionItemPresentation
import com.intellij.platform.searchEverywhere.presentations.SeRunnableActionItemPresentation
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Tests [SeRunnableActionItemPresentation.contentEquals], which decides whether a result row shows
 * the same action as a saved selection, see `SeSelectionListener`.
 */
class SeActionItemPresentationTest {
  private fun action(actionId: String, shortcut: String? = null, isEnabled: Boolean = true): SeRunnableActionItemPresentation =
    SeRunnableActionItemPresentation(
      commonData = SeActionItemPresentation.Common(text = "Delete to Line End", location = "Editor Actions"),
      actionId = actionId,
      isEnabled = isEnabled,
      shortcut = shortcut,
      isMultiSelectionSupported = false,
    )

  @Test
  fun isContentEqual_whenOnlyShortcutDiffers() {
    assertTrue(action("EditorDeleteToLineEnd").contentEquals(action("EditorDeleteToLineEnd", shortcut = "⌃⌥⇧O")))
  }

  @Test
  fun isContentEqual_whenOnlyEnabledStateDiffers() {
    assertTrue(action("EditorDeleteToLineEnd", isEnabled = true).contentEquals(action("EditorDeleteToLineEnd", isEnabled = false)))
  }

  @Test
  fun isNotContentEqual_whenActionIdDiffers() {
    assertFalse(action("EditorDeleteToLineEnd").contentEquals(action("EditorDeleteLine")))
  }
}
