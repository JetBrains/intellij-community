// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.editor

import com.intellij.codeInsight.hint.HintManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.util.text.StringUtil.isLineBreak
import com.intellij.openapi.vcs.VcsBundle
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.platform.vcs.patch.lang.lexer.PatchLexer
import com.intellij.platform.vcs.patch.lang.lexer.lineBreakEnd
import com.intellij.platform.vcs.patch.lang.psi.PatchFile
import com.intellij.platform.vcs.patch.lang.psi.PatchHunkHeader
import com.intellij.psi.TokenType
import com.intellij.util.text.CharArrayUtil
import java.awt.datatransfer.StringSelection

private const val UNIFIED_HUNK_HEADER = "@@ "

/**
 * Copies one side of the selected hunk lines of a patch, without the prefixes.
 * Without a selection, it copies one side of the hunk of the caret.
 */
internal abstract class PatchCopySideAction(private val after: Boolean) : DumbAwareAction() {
  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    e.presentation.isEnabledAndVisible = e.getData(CommonDataKeys.EDITOR) != null &&
                                         PatchFile.hasPatchLanguage(e.getData(CommonDataKeys.VIRTUAL_FILE))
  }

  override fun actionPerformed(e: AnActionEvent) {
    val editor = e.getData(CommonDataKeys.EDITOR) ?: return
    val caret = editor.caretModel.primaryCaret
    val text = PatchSideText.extract(editor.document.immutableCharSequence, caret.selectionStart, caret.selectionEnd, after)
    if (text == null) {
      HintManager.getInstance().showInformationHint(editor, VcsBundle.message("patch.copy.side.nothing.to.copy"))
    }
    else {
      CopyPasteManager.getInstance().setContents(StringSelection(text))
    }
  }
}

internal class PatchCopyAfterTextAction : PatchCopySideAction(after = true)

internal class PatchCopyBeforeTextAction : PatchCopySideAction(after = false)

/**
 * Builds one side of the hunk lines of a patch.
 *
 * The after side is the context and the added lines, the before side is the context and the removed lines.
 * An empty line between two lines of a unified hunk is a context line, as in `PatchReader`.
 * Each kept line gives its text without the prefix, plus a line break.
 * The `\ No newline at end of file` marker gives no line.
 *
 * Only a unified hunk gives lines. A context hunk (`***************`) gives no line: a known limit.
 *
 * The copy actions and this object are in `intellij.platform.vcs.patch.shared`.
 * They read only the editor text, so they run on the frontend without RPC.
 */
internal object PatchSideText {
  /**
   * With `startOffset == endOffset`, it takes the whole hunk of the caret, or gives null for a caret outside a unified
   * hunk. Otherwise it takes the whole lines from the line of [startOffset] to the line of [endOffset]. The line of
   * [endOffset] is not taken when [endOffset] is its line start.
   *
   * The lexer starts at the nearest `@@ ` line at or above the first line, or at the first line without one.
   * So the cost is bounded by the hunk and the selection.
   *
   * @return the text of the [after] side or of the before side, or null when no line is kept
   */
  fun extract(text: CharSequence, startOffset: Int, endOffset: Int, after: Boolean): String? {
    val firstLineStart = lineStart(text, startOffset)
    val hunkHeaderStart = hunkHeaderAtOrAbove(text, firstLineStart)
    if (startOffset == endOffset) {
      if (hunkHeaderStart == null) return null
      val hunkEnd = hunkEnd(text, hunkHeaderStart)
      if (firstLineStart >= hunkEnd) return null
      return collect(text, hunkHeaderStart, hunkHeaderStart, hunkEnd, after)
    }
    val rangeEnd = if (lineStart(text, endOffset) == endOffset) endOffset else lineEnd(text, endOffset) + 1
    return collect(text, hunkHeaderStart ?: firstLineStart, firstLineStart, rangeEnd, after)
  }

  private fun collect(text: CharSequence, lexStart: Int, rangeStart: Int, rangeEnd: Int, after: Boolean): String? {
    val kept = if (after) PatchTokenTypes.ADDED_LINE else PatchTokenTypes.REMOVED_LINE
    val result = StringBuilder()
    var inUnifiedHunk = false
    var pendingEmptyLines = 0
    val lexer = PatchLexer()
    lexer.start(text, lexStart, text.length, 0)
    while (lexer.tokenType != null && lexer.tokenStart < rangeEnd) {
      val type = lexer.tokenType
      val start = lexer.tokenStart
      val end = lexer.tokenEnd
      when {
        type == PatchTokenTypes.HUNK_HEADER -> {
          inUnifiedHunk = text.startsWith(UNIFIED_HUNK_HEADER, start)
          pendingEmptyLines = 0
        }
        type == TokenType.WHITE_SPACE -> {
          pendingEmptyLines = if (inUnifiedHunk) countEmptyLines(text, start, end, rangeStart, rangeEnd) else 0
        }
        inUnifiedHunk && type in PatchHunkHeader.HUNK_LINES -> {
          repeat(pendingEmptyLines) { result.append('\n') }
          pendingEmptyLines = 0
          if (start >= rangeStart && (type == PatchTokenTypes.CONTEXT_LINE || type == kept)) {
            result.append(text, start + 1, end).append('\n')
          }
        }
        else -> {
          inUnifiedHunk = false
          pendingEmptyLines = 0
        }
      }
      lexer.advance()
    }
    return if (result.isEmpty()) null else result.toString()
  }

  /** The start of the first token after the hunk of [headerStart], or the text length. */
  private fun hunkEnd(text: CharSequence, headerStart: Int): Int {
    val lexer = PatchLexer()
    lexer.start(text, headerStart, text.length, 0)
    lexer.advance()
    while (lexer.tokenType == TokenType.WHITE_SPACE || lexer.tokenType in PatchHunkHeader.HUNK_LINES) {
      lexer.advance()
    }
    return if (lexer.tokenType == null) text.length else lexer.tokenStart
  }

  /**
   * Counts the empty lines of a line break token that start in the range.
   * The first line break ends the line before the token, and each next one ends an empty line.
   */
  private fun countEmptyLines(text: CharSequence, start: Int, end: Int, rangeStart: Int, rangeEnd: Int): Int {
    var count = 0
    var first = true
    var i = start
    while (i < end) {
      if (!first && i >= rangeStart && i < rangeEnd) count++
      first = false
      i = lineBreakEnd(text, i, end)
    }
    return count
  }

  /**
   * Returns the start of the `@@ ` line at or above [lineStart], or null.
   * The scan stops at the first line that cannot be in the body of a unified hunk, so its cost is bounded by the hunk.
   */
  private fun hunkHeaderAtOrAbove(text: CharSequence, lineStart: Int): Int? {
    var start = lineStart
    while (true) {
      if (text.startsWith(UNIFIED_HUNK_HEADER, start)) return start
      if (start == 0 || start != lineStart && !isUnifiedBodyLine(text, start)) return null
      start = lineStart(text, start - 1)
    }
  }

  /** Returns true when the line at [start] can be in the body of a unified hunk: empty, or with a body prefix. */
  private fun isUnifiedBodyLine(text: CharSequence, start: Int): Boolean {
    if (start >= text.length) return true
    val c = text[start]
    return isLineBreak(c) || c == ' ' || c == '+' || c == '-' || c == '\\'
  }

  private fun lineStart(text: CharSequence, offset: Int): Int =
    CharArrayUtil.shiftBackwardUntil(text, offset.coerceAtMost(text.length) - 1, LINE_BREAKS) + 1

  private fun lineEnd(text: CharSequence, offset: Int): Int = CharArrayUtil.shiftForwardUntil(text, offset, LINE_BREAKS)

  private const val LINE_BREAKS = "\r\n"
}
