// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.ui.actions.styling;

import com.intellij.openapi.editor.Caret;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.psi.tree.IElementType;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.util.text.CharArrayUtil;
import org.intellij.plugins.markdown.lang.MarkdownElementTypes;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.regex.Pattern;

public class ToggleCodeSpanAction extends BaseToggleStateAction {

  @Override
  protected void addEmphasisToSelection(@NotNull Document document, @NotNull Caret caret, @NotNull TextRange selectionRange) {
    var text = document.getCharsSequence();
    int start = selectionRange.getStartOffset();
    int end = selectionRange.getEndOffset();
    int contentFirst = CharArrayUtil.shiftForward(text, start, end, " \t\n");
    if (contentFirst == end) {
      super.addEmphasisToSelection(document, caret, selectionRange);
      return;
    }
    int contentLast = CharArrayUtil.shiftBackward(text, start, end - 1, " \t\n");
    if (StringUtil.containsLineBreak(text.subSequence(start, contentFirst))) {
      start = document.getLineStartOffset(document.getLineNumber(contentFirst));
    }
    int lastLine = document.getLineNumber(contentLast);
    boolean includesFinalNewline = false;
    if (StringUtil.containsLineBreak(text.subSequence(contentLast + 1, end))) {
      int lastLineEnd = document.getLineEndOffset(lastLine);
      if (end == lastLineEnd + 1) {
        includesFinalNewline = true;
      }
      else {
        end = lastLineEnd;
      }
    }
    int firstLine = document.getLineNumber(start);
    boolean endsAtLineEnd = includesFinalNewline || end == document.getLineEndOffset(lastLine);
    var inlineRange = new TextRange(start, includesFinalNewline ? end - 1 : end);
    if (firstLine == lastLine && !endsAtLineEnd) {
      super.addEmphasisToSelection(document, caret, inlineRange);
      return;
    }

    var container = findContainer(document, caret, contentFirst, contentLast);
    var prefix = container == null ? "" : container.prefix();
    int firstLineStart = document.getLineStartOffset(firstLine);
    int markerEnd = container == null ? firstLineStart : container.contentOffset();
    boolean afterListMarker = container != null && container.line() == firstLine
                              && !StringUtil.equals(text.subSequence(firstLineStart, markerEnd), prefix);
    boolean startsAtLineStart = afterListMarker
                                ? start <= markerEnd
                                : LINE_MARKERS.matcher(text.subSequence(firstLineStart, start)).matches();
    if (firstLine == lastLine && !startsAtLineStart) {
      super.addEmphasisToSelection(document, caret, inlineRange);
      return;
    }

    var delimiter = backtickDelimiter(text, start, end, 3);
    var fence = prefix + delimiter;
    if (includesFinalNewline) {
      document.insertString(end, fence + "\n");
    }
    else {
      document.insertString(end, "\n" + fence + (endsAtLineEnd ? "" : "\n" + prefix));
    }
    if (container != null) {
      int fromLine = startsAtLineStart && !afterListMarker ? firstLine : firstLine + 1;
      for (int line = lastLine; line >= fromLine; line--) {
        int lineStart = document.getLineStartOffset(line);
        int lazyIndentEnd = container.lazyIndentEnd(text, lineStart, document.getLineEndOffset(line));
        if (lazyIndentEnd >= 0) {
          document.replaceString(lineStart, lazyIndentEnd, prefix);
        }
      }
    }
    if (!startsAtLineStart) {
      document.insertString(start, "\n" + fence + "\n" + prefix);
    }
    else if (afterListMarker) {
      document.insertString(markerEnd, delimiter + "\n" + prefix);
    }
    else {
      document.insertString(firstLineStart, fence + "\n");
    }
  }

  /**
   * The innermost block quote or list item that holds the whole selection.
   *
   * @param prefix the line prefix that puts a line into the content column of the container
   * @param line the first line of the container
   * @param contentOffset the offset of the content on the first line of the container
   * @param isBlockQuote whether the container is a block quote, not a list item
   */
  private record Container(@NotNull String prefix, int line, int contentOffset, boolean isBlockQuote) {
    /**
     * Checks whether the line from {@code lineStart} to {@code lineEnd} is a lazy continuation line of the container.
     * Such a line lacks the {@code >} markers of the container, or the indent of the list item content.
     *
     * @return the end of the line part to replace with the prefix, or -1 when the line is not lazy
     */
    int lazyIndentEnd(@NotNull CharSequence text, int lineStart, int lineEnd) {
      if (CharArrayUtil.isEmptyOrSpaces(text, lineStart, lineEnd)) {
        return -1;
      }
      int lineIndentEnd = CharArrayUtil.shiftForward(text, lineStart, lineEnd, " \t>");
      if (StringUtil.countChars(text.subSequence(lineStart, lineIndentEnd), '>') < StringUtil.countChars(prefix, '>')) {
        return lineStart;
      }
      return !isBlockQuote && width(text, lineStart, lineIndentEnd) < prefix.length() ? lineIndentEnd : -1;
    }
  }

  /**
   * Returns the column width of the text. The Markdown parser counts a tab as 4 columns.
   */
  private static int width(@NotNull CharSequence text, int from, int to) {
    int width = 0;
    for (int i = from; i < to; i++) {
      width += text.charAt(i) == '\t' ? 4 : 1;
    }
    return width;
  }

  /**
   * Matches the part of a line before its content: the indent, the {@code >} markers, and a list or task marker.
   */
  private static final Pattern LINE_MARKERS =
    Pattern.compile("[ \\t>]*(?:(?:[-*+]|\\d{1,9}[.)])[ \\t]+(?:\\[[ xX]][ \\t]+)?)?");

  private static @Nullable Container findContainer(@NotNull Document document, @NotNull Caret caret, int first, int last) {
    var project = caret.getEditor().getProject();
    var file = project == null ? null : PsiDocumentManager.getInstance(project).getPsiFile(document);
    if (file == null) {
      return null;
    }
    var firstElement = file.findElementAt(first);
    var lastElement = file.findElementAt(last);
    if (firstElement == null || lastElement == null) {
      return null;
    }
    for (var element = PsiTreeUtil.findCommonParent(firstElement, lastElement);
         element != null && !(element instanceof PsiFile);
         element = element.getParent()) {
      var type = PsiUtilCore.getElementType(element);
      if (type == MarkdownElementTypes.BLOCK_QUOTE || type == MarkdownElementTypes.LIST_ITEM) {
        int containerStart = element.getTextRange().getStartOffset();
        boolean isBlockQuote = type == MarkdownElementTypes.BLOCK_QUOTE;
        return createContainer(document.getCharsSequence(), document, containerStart, isBlockQuote);
      }
    }
    return null;
  }

  /**
   * Creates the container at {@code containerStart}.
   * Its prefix keeps the {@code >} markers of the first container line, and has spaces in all other columns.
   * Returns {@code null} for a list item without content on its first line.
   */
  private static @Nullable Container createContainer(@NotNull CharSequence text, @NotNull Document document, int containerStart, boolean isBlockQuote) {
    int line = document.getLineNumber(containerStart);
    int lineStart = document.getLineStartOffset(line);
    int lineEnd = document.getLineEndOffset(line);
    int offset = CharArrayUtil.shiftForward(text, containerStart, lineEnd, " \t");
    if (isBlockQuote) {
      offset = Math.min(offset + 1, lineEnd);
      if (offset < lineEnd && text.charAt(offset) == ' ') {
        offset++;
      }
    }
    else {
      while (offset < lineEnd && !Character.isWhitespace(text.charAt(offset))) {
        offset++;
      }
      offset = CharArrayUtil.shiftForward(text, offset, lineEnd, " \t");
      if (offset == lineEnd) {
        return null;
      }
    }
    var prefix = new StringBuilder();
    for (int i = lineStart; i < offset; i++) {
      char c = text.charAt(i);
      prefix.append(c == '>' ? ">" : c == '\t' ? "    " : " ");
    }
    return new Container(prefix.toString(), line, offset, isBlockQuote);
  }

  @Override
  protected @NotNull String getBoundString(@NotNull CharSequence text, int selectionStart, int selectionEnd) {
    return backtickDelimiter(text, selectionStart, selectionEnd, 1);
  }

  private static String backtickDelimiter(CharSequence text, int selectionStart, int selectionEnd, int minLength) {
    int maxBacktickSequenceSeen = 0;
    int curBacktickSequence = 0;
    for (int i = selectionStart; i < selectionEnd; ++i) {
      if (text.charAt(i) != '`') {
        curBacktickSequence = 0;
      }
      else {
        curBacktickSequence++;
        maxBacktickSequenceSeen = Math.max(maxBacktickSequenceSeen, curBacktickSequence);
      }
    }

    return "`".repeat(Math.max(minLength, maxBacktickSequenceSeen + 1));
  }

  @Override
  protected @Nullable String getExistingBoundString(@NotNull CharSequence text, int startOffset) {
    int to = startOffset;
    while (to < text.length() && text.charAt(to) == '`') {
      to++;
    }

    return text.subSequence(startOffset, to).toString();
  }

  @Override
  protected boolean shouldMoveToWordBounds() {
    return false;
  }

  @Override
  protected @NotNull IElementType getTargetNodeType() {
    return MarkdownElementTypes.CODE_SPAN;
  }
}
