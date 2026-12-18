// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.text;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Chunked scanning must return exactly what a single {@link StringSearcher#scan} over the whole range would return,
 * in particular for occurrences that straddle a chunk boundary.
 */
public class ChunkedStringSearchTest {
  private static final int CHUNK_SIZE = ChunkedStringSearch.CHUNK_SIZE;

  @Test
  public void findsOccurrencesStraddlingAChunkBoundary() {
    for (String pattern : new String[]{"x", "xy", "needle"}) {
      for (int shift = -pattern.length(); shift <= pattern.length(); shift++) {
        int at = CHUNK_SIZE + shift;
        StringBuilder builder = new StringBuilder("b".repeat(3 * CHUNK_SIZE));
        builder.replace(at, at + pattern.length(), pattern);
        String text = builder.toString();

        for (boolean forward : new boolean[]{true, false}) {
          StringSearcher searcher = new StringSearcher(pattern, true, forward);
          String message = "pattern '" + pattern + "' at " + at + ", forward=" + forward;
          assertEquals(at, ChunkedStringSearch.scan(searcher, text, 0, text.length()), message);
        }
      }
    }
  }

  @Test
  public void matchesPlainScanOnRandomText() {
    Random random = new Random(20260811);
    StringBuilder builder = new StringBuilder();
    for (int i = 0; i < 2 * CHUNK_SIZE + 1234; i++) {
      builder.append((char)('a' + random.nextInt(3)));
    }
    String text = builder.toString();

    for (String pattern : new String[]{"a", "ab", "abc", "abcabc"}) {
      for (boolean forward : new boolean[]{true, false}) {
        StringSearcher searcher = new StringSearcher(pattern, true, forward);
        for (int i = 0; i < 50; i++) {
          int a = random.nextInt(text.length() + 1);
          int b = random.nextInt(text.length() + 1);
          int start = Math.min(a, b);
          int end = Math.max(a, b);

          String message = "pattern '" + pattern + "', forward=" + forward + ", range [" + start + ", " + end + ")";
          assertEquals(searcher.scan(text, null, start, end), ChunkedStringSearch.scan(searcher, text, start, end), message);
        }
      }
    }
  }

  @Test
  public void handlesDegenerateRanges() {
    for (boolean forward : new boolean[]{true, false}) {
      StringSearcher searcher = new StringSearcher("ab", true, forward);
      String text = "ab-ab";
      assertEquals(-1, ChunkedStringSearch.scan(searcher, text, 0, 0));
      assertEquals(-1, ChunkedStringSearch.scan(searcher, text, 3, 3));
      assertEquals(-1, ChunkedStringSearch.scan(searcher, text, 1, 2));
      assertEquals(0, ChunkedStringSearch.scan(searcher, text, 0, 2));
      assertEquals(3, ChunkedStringSearch.scan(searcher, text, 3, 5));
    }
  }

  @Test
  public void handlesRangesNearIntegerMaxValue() {
    int length = Integer.MAX_VALUE - 1;
    CharSequence text = new CharSequence() {
      @Override
      public int length() {
        return length;
      }

      @Override
      public char charAt(int index) {
        return index >= length - 2 ? 'x' : 'a';
      }

      @Override
      public @NotNull CharSequence subSequence(int start, int end) {
        throw new UnsupportedOperationException();
      }
    };
    StringSearcher searcher = new StringSearcher("xx", true, true);
    assertEquals(length - 2, ChunkedStringSearch.scan(searcher, text, length - 100, length));
    assertEquals(-1, ChunkedStringSearch.scan(new StringSearcher("b", true, true), text, length - 100, length));
  }
}
