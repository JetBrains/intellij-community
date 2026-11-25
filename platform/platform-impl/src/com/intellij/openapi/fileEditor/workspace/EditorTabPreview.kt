// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace

import org.jetbrains.annotations.ApiStatus

/** If a new tab is a preview tab. */
@ApiStatus.Internal
enum class EditorTabPreview {
  /** The UI settings and the focus owner decide. */
  SETTINGS,

  /** A preview tab, when the preview setting is on. */
  PREVIEW,

  /** A preview tab, also when the preview setting is off. A permanent tab stays permanent. */
  FORCED_PREVIEW,
}
