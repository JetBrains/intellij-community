// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.openapi.editor.impl.FontFallbackIterator;
import com.intellij.openapi.editor.impl.FontInfo;
import com.intellij.util.BitUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.Font;
import java.util.List;

/**
 * Builds the fragments of a text in logical order: glyph fragments, tab fragments and special character fragments.
 */
final class LineFragmentBuilder {
  private LineFragmentBuilder() {
  }

  /**
   * Adds the fragments of the text from {@code start} to {@code end} to {@code fragments}.
   * A tab gets {@code tabFragment}, or a glyph when it is null.
   * A special character gets a fragment in {@code specialCharacterFont}, when the font is not null.
   */
  static void addFragments(
    @NotNull List<LineFragment> fragments,
    char[] text,
    int start,
    int end,
    byte level,
    @Nullable Font specialCharacterFont,
    @Nullable TabFragment tabFragment,
    @NotNull FontFallbackIterator ffi,
    @NotNull EditorViewSnapshot viewSnapshot
  ) {
    assert start < end;
    boolean isRtl = BitUtil.isSet(level, 1);
    int last = start;
    for (int i = start; i < end; i++) {
      char c = text[i];
      LineFragment specialFragment = null;
      if (c == '\t') {
        assert level == 0;
        specialFragment = tabFragment;
      } else if (specialCharacterFont != null) {
        // only BMP special chars are supported currently, so there's no need to check for surrogate pairs
        specialFragment = SpecialCharacterFragment.create(viewSnapshot, specialCharacterFont, c, text, i);
      }
      if (specialFragment != null) {
        addFragmentsNoTabs(fragments, text, last, i, isRtl, ffi, viewSnapshot);
        fragments.add(specialFragment);
        last = i + 1;
      }
    }
    addFragmentsNoTabs(fragments, text, last, end, isRtl, ffi, viewSnapshot);
    assert !fragments.isEmpty();
  }

  /**
   * Adds the fragments of the printable ASCII text from {@code start} to {@code end} to {@code fragments}, in a left-to-right run.
   * With {@code hasTabs}, the text can also have tabs, and each tab gets {@code tabFragment}.
   * The text between the tabs gets the font and the widths of {@code layout}.
   * The caller checked the chars, so the method reads them only to find the tabs and to measure the text.
   */
  static void addPrintableAsciiFragments(
    @NotNull List<LineFragment> fragments,
    char[] text,
    int start,
    int end,
    boolean hasTabs,
    @NotNull TabFragment tabFragment,
    @NotNull TextFonts.PrintableAsciiLayout layout,
    @NotNull EditorViewSnapshot viewSnapshot
  ) {
    assert start < end;
    int last = start;
    if (hasTabs) {
      for (int i = start; i < end; i++) {
        if (text[i] == '\t') {
          addPrintableAsciiGlyphFragments(fragments, text, last, i, layout, viewSnapshot);
          fragments.add(tabFragment);
          last = i + 1;
        }
      }
    }
    addPrintableAsciiGlyphFragments(fragments, text, last, end, layout, viewSnapshot);
  }

  private static void addPrintableAsciiGlyphFragments(
    List<LineFragment> fragments,
    char[] text,
    int start,
    int end,
    TextFonts.PrintableAsciiLayout layout,
    EditorViewSnapshot viewSnapshot
  ) {
    if (start >= end) {
      return;
    }
    FontInfo fontInfo = layout.getFont();
    if (viewSnapshot.gridSpec() != null || fontInfo.getFont().hasLayoutAttributes()) {
      createGlyphFragments(fragments, text, start, end, false, fontInfo, true, viewSnapshot);
    }
    else {
      fragments.add(new SimpleGlyphFragment(text, start, end, layout));
    }
  }

  private static void addFragmentsNoTabs(
    List<LineFragment> fragments,
    char[] text,
    int start,
    int end,
    boolean isRtl,
    FontFallbackIterator ffi,
    EditorViewSnapshot viewSnapshot
  ) {
    if (start >= end) {
      return;
    }
    for (ffi.start(text, start, end); !ffi.atEnd(); ffi.advance()) {
      int start0 = ffi.getStart();
      int end0 = ffi.getEnd();
      FontInfo fontInfo = ffi.getFontInfo();
      if (start0 < end0) {
        assert fontInfo != null;
        createGlyphFragments(fragments, text, start0, end0, isRtl, fontInfo, ffi.isPrintableAscii(), viewSnapshot);
      }
    }
  }

  private static void createGlyphFragments(
    List<LineFragment> fragments,
    char[] lineChars,
    int start,
    int end,
    boolean isRtl,
    FontInfo fontInfo,
    boolean printableAscii,
    EditorViewSnapshot viewSnapshot
  ) {
    CharacterGridSpec gridSpec = viewSnapshot.gridSpec();
    if (gridSpec != null) {
      // The grid owns the geometry of the text, so one fragment covers each run, also a run of plain ASCII
      fragments.add(new GridGlyphFragment(lineChars, start, end, isRtl, fontInfo, gridSpec, viewSnapshot.gridCellWidth()));
      return;
    }
    boolean needsLayout = isRtl || fontInfo.getFont().hasLayoutAttributes();
    boolean nonLatinText = false;
    if (!needsLayout && !printableAscii) {
      if (containsSurrogatePairs(lineChars, start, end - 1) || // no need to check last character for high surrogate
          Font.textRequiresLayout(lineChars, start, end)) {
        needsLayout = true;
        nonLatinText = true;
      }
    }
    if (!needsLayout) {
      LineFragment fragment = new SimpleGlyphFragment(lineChars, start, end, fontInfo);
      fragments.add(fragment);
      return;
    }
    int lastOffset = start;
    if (nonLatinText || containsNonLatinText(lineChars, start, end)) {
      // Split text by scripts. JDK does this as well inside 'Font.layoutGlyphVector',
      // but doing it here effectively disables brace matching logic in 'layoutGlyphVector',
      // which breaks ligatures in some cases (see JBR-10).
      Character.UnicodeScript lastScript = Character.UnicodeScript.COMMON;
      for (int i = start; i < end; i++) {
        int c = Character.codePointAt(lineChars, i, end);
        if (Character.isSupplementaryCodePoint(c)) {
          //noinspection AssignmentToForLoopParameter
          i++;
        }
        Character.UnicodeScript script = Character.UnicodeScript.of(c);
        if (script != Character.UnicodeScript.COMMON &&
            script != Character.UnicodeScript.INHERITED &&
            script != Character.UnicodeScript.UNKNOWN) {
          if (lastScript != script && lastScript != Character.UnicodeScript.COMMON) {
            LineFragment fragment = new ComplexGlyphFragment(lineChars, lastOffset, i, isRtl, fontInfo);
            fragments.add(fragment);
            lastOffset = i;
          }
          lastScript = script;
        }
      }
    }
    LineFragment fragment = new ComplexGlyphFragment(lineChars, lastOffset, end, isRtl, fontInfo);
    fragments.add(fragment);
  }

  private static boolean containsSurrogatePairs(char[] chars, int start, int end) {
    for (int i = start; i < end; i++) {
      if (Character.isHighSurrogate(chars[i]) &&
          Character.isLowSurrogate(chars[i + 1])) {
        return true;
      }
    }
    return false;
  }

  private static boolean containsNonLatinText(char[] chars, int start, int end) {
    for (int i = start; i < end; i++) {
      if (chars[i] >= 0x2ea /* first non-Latin code point */) {
        return true;
      }
    }
    return false;
  }
}
