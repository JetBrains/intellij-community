// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.shared

import com.intellij.openapi.util.NlsSafe
import org.jetbrains.annotations.ApiStatus

/**
 * Returns the CLI path that [text] holds.
 *
 * The function trims [text], removes one pair of surrounding double quotes, and trims again.
 * The Windows action "Copy as path" gives a quoted path.
 * The result is an empty text when [text] has no path.
 */
@ApiStatus.Internal
fun normalizeCliPath(text: String): @NlsSafe String {
  val trimmed = text.trim()
  val isQuoted = trimmed.length >= 2 && trimmed.first() == '"' && trimmed.last() == '"'
  return if (isQuoted) trimmed.substring(1, trimmed.length - 1).trim() else trimmed
}
