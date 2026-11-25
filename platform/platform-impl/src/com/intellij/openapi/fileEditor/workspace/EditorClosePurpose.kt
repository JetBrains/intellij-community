// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace

import org.jetbrains.annotations.ApiStatus

/** Who asks for a close. Only [USER] runs the pre-close checks. */
@ApiStatus.Internal
enum class EditorClosePurpose {
  /** A user asks, and the pre-close checks run. */
  USER,

  /** The tab moves. No check runs, and `CLOSING_TO_REOPEN` is on the file during the close. */
  REOPEN,

  /** Code closes the tab. No check runs. */
  PROGRAM,

  /** The project leaves. No check runs, and no window gets a refill. */
  PROJECT_CLOSED,

  /** The composite opened no editor. No check runs, and no window gets a refill. */
  UNAVAILABLE,
}
