// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.editor.impl.EditorImpl;
import com.intellij.openapi.editor.impl.EditorModelFixture;
import com.intellij.openapi.editor.impl.FontFallbackIterator;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Font;
import java.util.ArrayList;
import java.util.List;

import static com.intellij.openapi.editor.impl.EditorModelFixture.SURROGATE_PAIR;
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

  private FontFallbackIterator newIterator() {
    EditorFontResolver fontResolver = snapshot().fontResolver();
    return new FontFallbackIterator(fontResolver.editorFonts(), fontResolver.fontRenderContext(), Font.PLAIN);
  }

  private List<Class<?>> fragmentTypes(FontFallbackIterator ffi, String text) {
    List<LineFragment> fragments = new ArrayList<>();
    char[] chars = text.toCharArray();
    LineFragmentBuilder.addFragments(fragments, chars, 0, chars.length, (byte)0, null, null, ffi, snapshot());
    return ContainerUtil.map(fragments, Object::getClass);
  }

  private EditorViewSnapshot snapshot() {
    return ((EditorImpl)myFixture.getEditor()).getView().getSnapshotForTextLayout();
  }
}
