// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace

import org.jetbrains.annotations.ApiStatus

/** How much an open activates the tab. Each value includes the values before it. */
@ApiStatus.Internal
enum class EditorTabActivation {
  /** The tab opens. The selected tab and the current window stay. */
  BACKGROUND,

  /** The tab becomes the selected tab, and its window becomes the current window. */
  SELECT,

  /** [SELECT], and the editor gets the focus. */
  FOCUS,

  /** [FOCUS], also when another window or a tool window has the focus. */
  FORCE_FOCUS,
}
