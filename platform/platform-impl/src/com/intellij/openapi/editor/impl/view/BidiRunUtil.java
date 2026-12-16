// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.lang.CodeDocumentationAwareCommenter;
import com.intellij.lang.Commenter;
import com.intellij.lang.Language;
import com.intellij.lang.LanguageCommenters;
import com.intellij.openapi.editor.bidi.BidiRegionsSeparator;
import com.intellij.openapi.editor.bidi.LanguageBidiRegionsSeparator;
import com.intellij.openapi.editor.highlighter.HighlighterIterator;
import com.intellij.psi.StringEscapesTokenTypes;
import com.intellij.psi.TokenType;
import com.intellij.psi.tree.IElementType;
import com.intellij.util.BitUtil;
import com.intellij.util.text.CharArrayUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.text.Bidi;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class BidiRunUtil {
  private static final String WHITESPACE_CHARS = " \t";

  /**
   * Tells whether the text needs bidi runs: {@code viewSnapshot} has RTL enabled, and the text needs the bidi algorithm.
   */
  static boolean needsBidiRuns(EditorViewSnapshot viewSnapshot, char[] chars) {
    return viewSnapshot.rtlEnabled() && Bidi.requiresBidi(chars, 0, chars.length);
  }

  /**
   * Splits the text into bidi runs. Without {@code bidi}, the text is one left-to-right run.
   * Give the result of {@link #needsBidiRuns} as {@code bidi}.
   * A negative {@code startOffsetInEditor} marks a text outside the document.
   * For a text of the document, the method reads the tokens of the snapshot highlighter.
   */
  static List<LevelRun> createRuns(
    @NotNull EditorViewSnapshot viewSnapshot,
    char @NotNull [] chars,
    int startOffsetInEditor,
    boolean bidi
  ) {
    int textLength = chars.length;
    if (bidi) {
      return createRunsBidi(viewSnapshot, chars, startOffsetInEditor, textLength);
    }
    return Collections.singletonList(new LevelRun(0, textLength, (byte) 0));
  }

  private static @NotNull List<LevelRun> createRunsBidi(
    @NotNull EditorViewSnapshot viewSnapshot,
    char[] chars,
    int startOffsetInEditor,
    int textLength
  ) {
    int flags = viewSnapshot.bidiFlags();

    List<LevelRun> runs = new ArrayList<>();
    if (startOffsetInEditor < 0) {
      addRuns(runs, chars, 0, textLength, flags);
    } else {
      // skipping indent
      int relLastOffset = 0;
      while (relLastOffset < chars.length && WHITESPACE_CHARS.indexOf(chars[relLastOffset]) >= 0) {
        relLastOffset++;
      }
      addRuns(runs, chars, 0, relLastOffset, flags);
      // running bidi algorithm separately for text fragments corresponding to different lexer tokens
      IElementType lastToken = null;
      HighlighterIterator iterator = viewSnapshot.highlighter().createIterator(startOffsetInEditor + relLastOffset);
      while (!iterator.atEnd() && iterator.getStart() - startOffsetInEditor < textLength) {
        int iteratorRelStart = alignToCodePointBoundary(chars, iterator.getStart() - startOffsetInEditor);
        int iteratorRelEnd = alignToCodePointBoundary(chars, iterator.getEnd() - startOffsetInEditor);
        int relStartOffset = Math.max(relLastOffset, iteratorRelStart);
        //noinspection MathClampMigration
        int relEndOffset = Math.min(textLength, Math.max(relStartOffset, iteratorRelEnd));
        IElementType currentToken = iterator.getTokenType();
        int[] boundaries = getCommentPrefixAndOrSuffixBoundaries(chars, relStartOffset, relEndOffset, currentToken);
        if (boundaries != null) {
          // for comments, we process prefixes and suffixes separately from comment text
          addRuns(runs, chars, relLastOffset, relStartOffset, flags);
          addRuns(runs, chars, relStartOffset, boundaries[0], flags);
          addRuns(runs, chars, boundaries[0], boundaries[1], flags);
          lastToken = null;
          relLastOffset = boundaries[1];
        } else if (distinctTokens(lastToken, currentToken)) {
          addRuns(runs, chars, relLastOffset, relStartOffset, flags);
          lastToken = currentToken;
          relLastOffset = relStartOffset;
        }
        iterator.advance();
      }
      addRuns(runs, chars, relLastOffset, textLength, flags);
    }
    for (LevelRun run : runs) {
      assert !isInsideSurrogatePair(chars, run.startOffset());
      assert !isInsideSurrogatePair(chars, run.endOffset());
    }
    return runs;
  }

  private static void addRuns(
    @NotNull List<LevelRun> runs,
    char[] text,
    int start,
    int end,
    int flags
  ) {
    if (start < end && !Bidi.requiresBidi(text, start, end)) {
      addOrMergeRun(runs, new LevelRun(start, end, (byte) 0));
      return;
    }
    int afterLastTabPosition = start;
    for (int i = start; i < end; i++) {
      if (text[i] == '\t') {
        addRunsNoTabs(runs, text, afterLastTabPosition, i, flags);
        afterLastTabPosition = i + 1;
        addOrMergeRun(runs, new LevelRun(i, i + 1, (byte) 0));
      }
    }
    addRunsNoTabs(runs, text, afterLastTabPosition, end, flags);
  }

  private static void addRunsNoTabs(
    @NotNull List<LevelRun> runs,
    char[] text,
    int start,
    int end,
    int flags
  ) {
    if (start >= end) {
      return;
    }
    Bidi bidi = new Bidi(text, start, null, 0, end - start, flags);
    int runCount = bidi.getRunCount();
    for (int i = 0; i < runCount; i++) {
      LevelRun run = new LevelRun(
        start + bidi.getRunStart(i),
        start + bidi.getRunLimit(i),
        (byte) bidi.getRunLevel(i)
      );
      addOrMergeRun(runs, run);
    }
  }

  private static void addOrMergeRun(@NotNull List<LevelRun> runs, @NotNull LevelRun run) {
    if (!runs.isEmpty()) {
      LevelRun lastRun = runs.getLast();
      if (lastRun.canMergeWith(run)) {
        runs.removeLast();
        runs.add(lastRun.mergeWith(run));
        return;
      }
    }
    runs.add(run);
  }

  private static int[] getCommentPrefixAndOrSuffixBoundaries(char[] text, int start, int end, @Nullable IElementType token) {
    if (token == null) {
      return null;
    }
    Commenter commenter = LanguageCommenters.INSTANCE.forLanguage(token.getLanguage());
    if (!(commenter instanceof CodeDocumentationAwareCommenter cdaCommenter)) {
      return null;
    }
    if (token.equals(cdaCommenter.getLineCommentTokenType())) {
      String prefix = cdaCommenter.getLineCommentPrefix();
      if (prefix != null) {
        // some commenters (e.g. for Python) include space in comment prefix
        prefix = prefix.stripTrailing();
      }
      if (isValidSuffixOrPrefix(prefix) && CharArrayUtil.regionMatches(text, start, end, prefix)) {
        int start0 = Math.min(end, CharArrayUtil.shiftForward(text, start + prefix.length(), WHITESPACE_CHARS));
        return new int[]{start0, end};
      }
    } else if (token.equals(cdaCommenter.getBlockCommentTokenType())) {
      String prefix = cdaCommenter.getBlockCommentPrefix();
      String suffix = cdaCommenter.getBlockCommentSuffix();
      if (!isValidSuffixOrPrefix(prefix) || !isValidSuffixOrPrefix(suffix)) {
        return null;
      }
      int[] result = new int[]{start, end};
      boolean hasPrefixOrSuffix = false;
      if (CharArrayUtil.regionMatches(text, start, end, prefix)) {
        result[0] = start + prefix.length();
        hasPrefixOrSuffix = true;
      }
      if (CharArrayUtil.regionMatches(text, end - suffix.length(), end, suffix)) {
        result[1] = end - suffix.length();
        hasPrefixOrSuffix = true;
      }
      if (hasPrefixOrSuffix && result[0] < result[1]) {
        result[0] = Math.min(result[1], CharArrayUtil.shiftForward(text, result[0], WHITESPACE_CHARS));
        result[1] = Math.max(result[0], CharArrayUtil.shiftBackward(text, result[1] - 1, WHITESPACE_CHARS) + 1);
        return result;
      }
    }
    return null;
  }

  private static boolean distinctTokens(@Nullable IElementType token1, @Nullable IElementType token2) {
    if (token1 == token2) {
      return false;
    }
    if (token1 == null || token2 == null) {
      return true;
    }
    if (StringEscapesTokenTypes.STRING_LITERAL_ESCAPES.contains(token1) ||
        StringEscapesTokenTypes.STRING_LITERAL_ESCAPES.contains(token2)) {
      return false;
    }
    if (token1 != TokenType.WHITE_SPACE &&
        token2 != TokenType.WHITE_SPACE &&
        !token1.getLanguage().is(token2.getLanguage())) {
      return true;
    }
    Language language = token1.getLanguage();
    if (language == Language.ANY) {
      language = token2.getLanguage();
    }
    BidiRegionsSeparator separator = LanguageBidiRegionsSeparator.getInstance().forLanguage(language);
    return separator.createBorderBetweenTokens(token1, token2);
  }

  private static boolean isValidSuffixOrPrefix(String value) {
    return value != null &&
           !value.isEmpty() &&
           !Character.isLowSurrogate(value.charAt(0)) &&
           !Character.isHighSurrogate(value.charAt(value.length() - 1));
  }

  private static int alignToCodePointBoundary(char[] text, int offset) {
    return isInsideSurrogatePair(text, offset) ? offset - 1 : offset;
  }

  private static boolean isInsideSurrogatePair(char[] text, int offset) {
    return offset > 0 &&
           offset < text.length &&
           Character.isHighSurrogate(text[offset - 1]) &&
           Character.isLowSurrogate(text[offset]);
  }

  /**
   * A part of a text with one bidi level, before a layout splits it into chunks. Thread-safe.
   *
   * @param startOffset the start of the part in the text
   * @param endOffset   the end of the part in the text
   * @param level       the bidi level of the part
   */
  record LevelRun(int startOffset, int endOffset, byte level) {
    boolean isRtl() {
      return BitUtil.isSet(level, 1);
    }

    boolean canMergeWith(@NotNull LevelRun other) {
      return level == 0 && other.level == 0;
    }

    @NotNull LevelRun mergeWith(@NotNull LevelRun other) {
      assert endOffset == other.startOffset;
      return new LevelRun(startOffset, other.endOffset, (byte) 0);
    }
  }
}
