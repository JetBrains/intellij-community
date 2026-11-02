// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.actions

import com.intellij.openapi.actionSystem.DataKey
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Experimental
object TerminalPlatformDataKeys {
  @JvmField
  val CLASSIC_TERMINAL_SELECTED_TEXT_KEY: DataKey<String> = DataKey.create("JBTerminalWidget selected text")
}
