// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.editor.impl.EditorImpl;
import com.intellij.openapi.editor.impl.EditorModelFixture;
import com.intellij.openapi.editor.impl.FontFallbackIterator;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.MockFontLayoutService;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Font;
import java.util.ArrayList;
import java.util.List;

import static com.intellij.openapi.editor.impl.EditorModelFixture.SURROGATE_PAIR;
import static com.intellij.openapi.editor.impl.EditorModelFixture.TEST_DESCENT;
import static com.intellij.openapi.editor.impl.EditorModelFixture.TEST_LINE_HEIGHT;
import static com.intellij.openapi.editor.impl.EditorModelFixtureKt.editorModelFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightModuleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.assertj.core.api.Assertions.assertThat;

/// @noinspection KotlinInternalInJava, SuspiciousPackagePrivateAccess
@TestApplication
public class LineFragmentBuilderTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private final TestFixture<EditorModelFixture> editorFixture = editorModelFixture(codeInsightModuleFixture(projectFixture));

  private EditorModelFixture myFixture;

  @BeforeEach
  void setUp() {
    myFixture = editorFixture.get();
  }

  @Test
  public void testTextBelowCombiningMarksGetsSimpleGlyphFragments() {
    myFixture.runTest(() -> {
      myFixture.initText("x");
      assertThat(fragmentTypes(newIterator(), "ab")).containsOnly(SimpleGlyphFragment.class);
      assertThat(fragmentTypes(newIterator(), "ab\u00e9\u02ff")).containsOnly(SimpleGlyphFragment.class);
    });
  }

  @Test
  public void testSurrogatePairNeedsLayout() {
    myFixture.runTest(() -> {
      myFixture.initText("x");
      assertThat(fragmentTypes(newIterator(), "a" + SURROGATE_PAIR + "b")).contains(ComplexGlyphFragment.class);
    });
  }

  @Test
  public void testSurrogatePairAfterAsciiTextOfTheSameIteratorNeedsLayout() {
    myFixture.runTest(() -> {
      myFixture.initText("x");
      FontFallbackIterator ffi = newIterator();
      assertThat(fragmentTypes(ffi, "ab")).containsOnly(SimpleGlyphFragment.class);
      assertThat(fragmentTypes(ffi, "a" + SURROGATE_PAIR + "b")).contains(ComplexGlyphFragment.class);
    });
  }

  @Test
  public void testComplexScriptNeedsLayout() {
    myFixture.runTest(() -> {
      myFixture.initText("x");
      assertThat(fragmentTypes(newIterator(), "a\u0915\u093f")).contains(ComplexGlyphFragment.class);
    });
  }

  @Test
  public void testTabSplitsPrintableAsciiText() {
    myFixture.runTest(() -> {
      myFixture.initText("x");
      assertThat(fragmentTypes(newIterator(), "ab\tcd", null, snapshot().tabFragment()))
        .containsExactly(SimpleGlyphFragment.class, TabFragment.class, SimpleGlyphFragment.class);
    });
  }

  @Test
  public void testSpecialCharacterSplitsPrintableAsciiText() {
    myFixture.runTest(() -> {
      myFixture.initText("x");
      assertThat(fragmentTypes(newIterator(), "ab\u0001cd", specialCharacterFont(), null))
        .containsExactly(SimpleGlyphFragment.class, SpecialCharacterFragment.class, SimpleGlyphFragment.class);
    });
  }

  @Test
  public void testSurrogatePairAfterSpecialCharacterNeedsLayout() {
    myFixture.runTest(() -> {
      myFixture.initText("x");
      assertThat(fragmentTypes(newIterator(), "a\u0001b" + SURROGATE_PAIR, specialCharacterFont(), null))
        .startsWith(SimpleGlyphFragment.class, SpecialCharacterFragment.class)
        .contains(ComplexGlyphFragment.class);
    });
  }

  @Test
  public void testPrintableAsciiTextAfterSpecialCharacterAndNonAsciiTextGetsSimpleGlyphFragments() {
    myFixture.runTest(() -> {
      myFixture.initText("x");
      assertThat(fragmentTypes(newIterator(), "\u00e9\u0001ab", specialCharacterFont(), null))
        .containsExactly(SimpleGlyphFragment.class, SpecialCharacterFragment.class, SimpleGlyphFragment.class);
    });
  }

  /**
   * The printable ASCII path gives the fragments of the general path: the same types, the same lengths and the same x of each offset.
   * Each char has its own width, so a wrong width is visible.
   */
  @Test
  public void testPrintableAsciiFragmentsAreTheFragmentsOfTheGeneralPath() {
    myFixture.runTest(() -> {
      FontLayoutService.setInstance(new MockFontLayoutService(codePoint -> 5 + codePoint % 7, TEST_LINE_HEIGHT, TEST_DESCENT));
      myFixture.initText("x");
      EditorViewSnapshot snapshot = snapshot();
      char[] chars = "\tab cd\t\tef~ \t!".toCharArray();
      List<LineFragment> general = new ArrayList<>();
      LineFragmentBuilder.addFragments(general, chars, 0, chars.length, (byte)0, null, snapshot.tabFragment(), newIterator(), snapshot);
      TextFonts.PrintableAsciiLayout layout = snapshot.fontResolver().editorFonts().printableAsciiLayout(Font.PLAIN);
      assertThat(layout).isNotNull();
      List<LineFragment> printableAscii = new ArrayList<>();
      TabFragment tabFragment = snapshot.tabFragment();
      LineFragmentBuilder.addPrintableAsciiFragments(printableAscii, chars, 0, chars.length, true, tabFragment, layout, snapshot);
      assertThat(describe(printableAscii)).isEqualTo(describe(general)).hasSize(7);
    });
  }

  /**
   * Describes each fragment by its type, its length and the x of each of its offsets from the x 0.
   */
  private static List<String> describe(List<LineFragment> fragments) {
    return ContainerUtil.map(fragments, fragment -> {
      StringBuilder description = new StringBuilder(fragment.getClass().getSimpleName());
      for (int offset = 0; offset <= fragment.getLength(); offset++) {
        description.append(' ').append(fragment.offsetToX(0, 0, offset));
      }
      return description.toString();
    });
  }

  private static Font specialCharacterFont() {
    return new Font(Font.SANS_SERIF, Font.PLAIN, 10);
  }

  private FontFallbackIterator newIterator() {
    EditorFontResolver fontResolver = snapshot().fontResolver();
    return new FontFallbackIterator(fontResolver.editorFonts(), fontResolver.fontRenderContext(), Font.PLAIN);
  }

  private List<Class<?>> fragmentTypes(FontFallbackIterator ffi, String text) {
    return fragmentTypes(ffi, text, null, null);
  }

  private List<Class<?>> fragmentTypes(
    FontFallbackIterator ffi,
    String text,
    @Nullable Font specialCharacterFont,
    @Nullable TabFragment tabFragment
  ) {
    List<LineFragment> fragments = new ArrayList<>();
    char[] chars = text.toCharArray();
    LineFragmentBuilder.addFragments(fragments, chars, 0, chars.length, (byte)0, specialCharacterFont, tabFragment, ffi, snapshot());
    return ContainerUtil.map(fragments, Object::getClass);
  }

  private EditorViewSnapshot snapshot() {
    return ((EditorImpl)myFixture.getEditor()).getView().getSnapshotForTextLayout();
  }
}
