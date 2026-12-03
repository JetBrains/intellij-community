// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.impl;

import com.intellij.execution.filters.HyperlinkInfo;
import com.intellij.execution.ui.ConsoleViewContentType;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;

/**
 * Stores list of tokens (a token is {@link TokenInfo} which is a text plus {@link ConsoleViewContentType} plus {@link HyperlinkInfo}).
 * Tries to maintain the total token text length not more than {@link #maxCapacity}, trims tokens from the beginning on overflow.
 * Not thread-safe.
 *
 * Add token via {@link #print(String, ConsoleViewContentType, HyperlinkInfo)}
 * Get all tokens via {@link #drain()}
 */
@ApiStatus.Internal
public final class TokenBuffer {
  // special token which means that the deferred text starts with "\r" so it shouldn't be appended to the document end.
  // Instead, the last line of the document should be removed
  public static final TokenInfo CR_TOKEN = new TokenInfo(ConsoleViewContentType.SYSTEM_OUTPUT, "\r", null, null);
  private final int maxCapacity;  // if size becomes > maxCapacity we should trim tokens from the beginning
  private final Deque<TokenInfo> tokens = new ArrayDeque<>(10); // each call to print() is stored here
  private int size; // total lengths of all tokens except CR_TOKEN
  private int startIndex; // index of text start in the first TokeInfo. This TokenInfo can become sliced after total size overflows maxCapacity
  private int documentLinesAboveCR; // number of document lines above the last one that CR_TOKEN also removes

  @ApiStatus.Internal
  public TokenBuffer(int maxCapacity) {
    this.maxCapacity = maxCapacity;
    if (maxCapacity <= 0) throw new IllegalArgumentException(String.valueOf(maxCapacity));
  }

  public void print(
    @NotNull String text,
    @NotNull ConsoleViewContentType contentType,
    @Nullable HyperlinkInfo info,
    @Nullable Object textId
  ) {
    int start = 0;
    while (start < text.length()) {
      if (hasTrailingCR()) {
        combineTrailingCRWith(text);
      }
      int crIndex = text.indexOf('\r', start);
      if (crIndex == -1 || crIndex == text.length() - 1) {
        TokenInfo tokenInfo = new TokenInfo(contentType, text.substring(start), info, textId);
        tokens.addLast(tokenInfo);
        size += tokenInfo.length();
        break;
      }

      if (start!=crIndex) {
        TokenInfo tokenInfo = new TokenInfo(contentType, text.substring(start, crIndex), info, textId);
        tokens.addLast(tokenInfo);
        size += tokenInfo.length();
      }
      removeLastLine();
      // text[start..crIndex) should be removed
      start = crIndex + 1;
    }
    trim();
  }

  // has to combine "\r" from the previous token with "\n" from current token to make it LF
  private boolean hasTrailingCR() {
    TokenInfo last = tokens.peekLast();
    return last != null && last != CR_TOKEN && StringUtil.endsWithChar(last.getText(), '\r');
  }

  // \r with \n should be \n
  // \r with other character c should be remove last line, c
  private void combineTrailingCRWith(@NotNull String currentText) {
    if (StringUtil.startsWith(currentText, "\n")) {
      TokenInfo last = tokens.removeLast();
      String lastText = last.getText();
      int lastLength = lastText.length();
      if (lastLength != 1) {
        String lastTextWithNoCR = lastText.substring(0, lastLength - 1);
        TokenInfo newLast = new TokenInfo(last.contentType, lastTextWithNoCR, last.getHyperlinkInfo(), last.getTextId());
        tokens.addLast(newLast);
        size --;
      }
      return;
    }
    removeLastLine();
  }

  /**
   * Removes the last line and the line above it, together with the line break between them.
   * It's the same as {@code \r ESC[1A ESC[K} in a terminal.
   */
  @ApiStatus.Internal
  public void removeLineAbove() {
    removeLastLine();
    removeLastLineBreak();
    removeLastLine();
  }

  @ApiStatus.Internal
  public int getDocumentLinesAboveCR() {
    return documentLinesAboveCR;
  }

  private void removeLastLine() {
    // when \r happens, need to delete the last line
    while (!tokens.isEmpty() && tokens.peekLast() != CR_TOKEN) {
      TokenInfo last = tokens.removeLast();
      String text = last.getText();
      int lfIndex = text.lastIndexOf('\n');
      if (lfIndex != -1) {
        // split token
        TokenInfo newToken = new TokenInfo(last.contentType, text.substring(0, lfIndex + 1), last.getHyperlinkInfo(), last.getTextId());
        tokens.addLast(newToken);
        size -= text.length() - newToken.length();
        return;
      }
      // remove the token entirely, move to the previous
      size -= text.length();
    }
    if (tokens.isEmpty()) {
      // \r at the very beginning. return CR_TOKEN to signal this
      // because CR_TOKEN does not add a character, it does not change the size
      tokens.addLast(CR_TOKEN);
    }
  }

  private void trim() {
    // toss tokens from the beginning until size became < maxCapacity
    int excess = size - maxCapacity;
    while (excess > startIndex) {
      TokenInfo info = tokens.getFirst();
      int length = info == CR_TOKEN ? 0 : info.length();
      if (length > excess) {
        // slice a part of this info
        startIndex = excess;
        break;
      }
      startIndex = 0;
      tokens.removeFirst();
      size -= length;
      excess = size - maxCapacity;
    }
    assert startIndex >= 0 && size >= 0 && maxCapacity >= 0: "startIndex="+startIndex+"; size="+size+"; maxCapacity="+maxCapacity;
    //assert tokens.toList().stream().mapToInt(TokenInfo::length).sum() == size;
  }

  // the last token is CR_TOKEN or ends with '\n' after removeLastLine()
  private void removeLastLineBreak() {
    TokenInfo last = tokens.getLast();
    if (last == CR_TOKEN) {
      documentLinesAboveCR++;
      return;
    }
    tokens.removeLast();
    String text = last.getText();
    if (text.length() > 1) {
      tokens.addLast(new TokenInfo(
        last.contentType,
        text.substring(0, text.length() - 1),
        last.getHyperlinkInfo(),
        last.getTextId())
      );
    }
    size--;
  }

  @ApiStatus.Internal
  public int length() {
    return size - startIndex;
  }

  @ApiStatus.Internal
  public boolean isEmpty() {
    // actual size and amount of tokens in the buffer could be different, because the carriage return symbol could be presented
    // in the buffer, but it has no effect on the actual value of the buffer
    return tokens.isEmpty();
  }

  @ApiStatus.Internal
  public void clear() {
    tokens.clear();
    startIndex = 0;
    size = 0;
    documentLinesAboveCR = 0;
  }

  private static @NotNull @Unmodifiable CharSequence getRawText(@NotNull List<? extends TokenInfo> tokens) {
    int size = 0;
    for (TokenInfo token : tokens) {
      size += token.getText().length();
    }
    StringBuilder result = new StringBuilder(size);
    for (TokenInfo token : tokens) {
      result.append(token.getText());
    }
    return result.toString();
  }

  // the first token may be CR_TOKEN meaning that instead of appending it we should delete the last line of the document
  // all the remaining text is guaranteed not to contain CR_TOKEN - they can be appended safely to the document end
  @NotNull
  public @Unmodifiable List<TokenInfo> drain() {
    if (hasTrailingCR()) {
      removeLastLine();
    }
    try {
      return getInfos();
    }
    finally {
      clear();
    }
  }

  private @NotNull @Unmodifiable List<TokenInfo> getInfos() {
    List<TokenInfo> list = tokens.isEmpty() ? Collections.emptyList() : new ArrayList<>(tokens);
    if (startIndex != 0) {
      // slice the first token
      TokenInfo first = list.getFirst();
      TokenInfo sliced =
        new TokenInfo(first.contentType, first.getText().substring(startIndex), first.getHyperlinkInfo(), first.getTextId());
      return ContainerUtil.concat(Collections.singletonList(sliced), list.subList(1, list.size()));
    }
    return list;
  }

  public int getCycleBufferSize() {
    return maxCapacity;
  }

  @ApiStatus.Internal
  public static final class TokenInfo {
    public final @NotNull ConsoleViewContentType contentType;
    private final String text;
    private final HyperlinkInfo myHyperlinkInfo;
    private final Object textId;

    public TokenInfo(@NotNull ConsoleViewContentType contentType,
                     @NotNull String text,
                     @Nullable HyperlinkInfo hyperlinkInfo,
                     @Nullable Object textId) {
      this.contentType = contentType;
      myHyperlinkInfo = hyperlinkInfo;
      this.textId = textId;
      this.text = text;
    }

    @ApiStatus.Internal
    public int length() {
      return text.length();
    }

    @Override
    public String toString() {
      return contentType + "[" + length() + "]";
    }

    @ApiStatus.Internal
    public HyperlinkInfo getHyperlinkInfo() {
      return myHyperlinkInfo;
    }

    @ApiStatus.Internal
    public @Nullable Object getTextId() {
      return textId;
    }

    @NotNull
    @ApiStatus.Internal
    public String getText() {
      return text;
    }
  }

  @Override
  public String toString() {
    return getRawText(getInfos()).toString();
  }
}
