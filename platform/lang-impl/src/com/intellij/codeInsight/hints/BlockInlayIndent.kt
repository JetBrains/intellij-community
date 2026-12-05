// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hints

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ex.util.EditorUtil

/**
 * Measures the width of the spaces and tabs from [start] to [end] in [text].
 * It uses no coordinate mapping of [editor], so batch mode permits it.
 */
internal fun measureIndentWithoutMapping(text: CharSequence, start: Int, end: Int, editor: Editor): Int {
  val spaceWidth = EditorUtil.getPlainSpaceWidth(editor)
  val tabSize = EditorUtil.getTabSize(editor)
  var columns = 0
  var offset = start
  while (offset < end) {
    val c = text[offset++]
    if (c == '\t') {
      columns += (columns / tabSize + 1) * tabSize
    } else {
      columns += 1
    }
  }
  return columns * spaceWidth
}
