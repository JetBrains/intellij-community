// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hint

import com.intellij.openapi.editor.ex.TooltipAction
import com.intellij.openapi.util.NlsContexts
import org.jetbrains.annotations.ApiStatus
import javax.swing.Icon

@ApiStatus.Internal
data class TooltipContent @JvmOverloads constructor(
  val html: @NlsContexts.Tooltip String,
  val expanded: Boolean,
  val active: Boolean,
  val descriptionToggle: Boolean = false,
  val action: TooltipAction? = null,
  val icon: Icon? = null,
  val diagnostic: Boolean = false,
)
