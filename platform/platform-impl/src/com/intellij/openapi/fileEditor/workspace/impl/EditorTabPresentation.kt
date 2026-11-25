// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.text.HtmlChunk
import org.jetbrains.annotations.ApiStatus
import java.awt.Color
import javax.swing.Icon

/** The six values that a project gives for the tab of a composite. */
@ApiStatus.Internal
data class EditorTabPresentation(
  val title: @NlsContexts.TabTitle String,
  val icon: Icon?,
  val tooltip: HtmlChunk?,
  val backgroundColor: Color?,
  val foregroundColor: Color?,
  val textAttributes: TextAttributes?,
)
