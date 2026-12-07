// Copyright 2000-2026 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.editor.impl;

import com.intellij.lang.LanguageAnnotators;
import com.intellij.lang.LanguageExtensionPoint;
import com.intellij.lang.annotation.AnnotationHolder;
import com.intellij.lang.annotation.Annotator;
import com.intellij.lang.annotation.HighlightSeverity;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.HighlighterColors;
import com.intellij.openapi.editor.colors.EditorColorsScheme;
import com.intellij.openapi.editor.colors.impl.DefaultColorsScheme;
import com.intellij.openapi.editor.colors.impl.EditorColorsSchemeImpl;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.editor.ex.MarkupModelEx;
import com.intellij.openapi.editor.ex.RangeHighlighterEx;
import com.intellij.openapi.editor.markup.MarkupModel;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.openapi.extensions.DefaultPluginDescriptor;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.ExtensionTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Font;
import java.util.Collections;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Dmitry Avdeev
 */
@TestApplication
public class DocumentMarkupModelTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  @Test
  public void testInfoTestAttributes() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    LanguageExtensionPoint<Annotator> extension = new LanguageExtensionPoint<>("TEXT", new TestAnnotator());
    extension.setPluginDescriptor(new DefaultPluginDescriptor("DocumentMarkupModelTest"));
    ExtensionTestUtil.maskExtensions(LanguageAnnotators.EP_NAME, Collections.singletonList(extension), myFixture.getTestRootDisposable());
    myFixture.configureByText(PlainTextFileType.INSTANCE, "foo");
    EditorColorsScheme scheme = new EditorColorsSchemeImpl(new DefaultColorsScheme()){{initFonts();}};
    scheme.setAttributes(HighlighterColors.TEXT, new TextAttributes(Color.black, Color.white, null, null, Font.PLAIN));
    runInEdtAndWait(() -> ((EditorEx)myFixture.getEditor()).setColorsScheme(scheme));
    myFixture.doHighlighting();
    MarkupModel model = DocumentMarkupModel.forDocument(myFixture.getEditor().getDocument(), myFixture.getProject(), false);
    RangeHighlighter[] highlighters = ContainerUtil.findAllAsArray(model.getAllHighlighters(), h->h.isValid());
    assertThat(highlighters).hasSize(1);
    TextAttributes attributes = highlighters[0].getTextAttributes(scheme);
    assertThat(attributes).isNotNull();
    assertThat(attributes.getBackgroundColor()).isNull();
    assertThat(attributes.getForegroundColor()).isNull();
  }

  @Test
  public void testPersistentHighlighterUpdateOnPartialDocumentUpdate() {
    Document document = new DocumentImpl("line0\nline1\nline2");
    MarkupModelEx model = (MarkupModelEx)DocumentMarkupModel.forDocument(document, projectFixture.get(), true);
    RangeHighlighterEx highlighter = model.addPersistentLineHighlighter(null, 2, 0);
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.deleteString(document.getLineStartOffset(1), document.getTextLength()));
    assertFalse(highlighter.isValid());
  }

  @Test
  public void testUpdateOfPersistentAndNormalHighlightersIsIndependent() {
    Document document = new DocumentImpl("\n\n\n\n\n");
    MarkupModelEx model = (MarkupModelEx)DocumentMarkupModel.forDocument(document, projectFixture.get(), true);
    RangeHighlighter h = model.addLineHighlighter(2, 0, null);
    model.addPersistentLineHighlighter(2, 0, null);
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.deleteString(1, 4));
    assertFalse(h.isValid());
  }

  @Test
  public void testCorrectUpdateOfPersistentHighlighterAfterFarAwayChange() {
    Document document = new DocumentImpl("\n\n\n");
    MarkupModelEx model = (MarkupModelEx)DocumentMarkupModel.forDocument(document, projectFixture.get(), true);
    RangeHighlighter h = model.addPersistentLineHighlighter(null, 2, 0);
    assertTrue(h.isValid());
    assertEquals(2, h.getStartOffset());
    assertEquals(2, h.getEndOffset());

    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.deleteString(0, 1));
    assertTrue(h.isValid());
    assertEquals(1, h.getStartOffset());
    assertEquals(1, h.getEndOffset());

    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.replaceString(0, 2, " \n\n "));
    assertTrue(h.isValid());
    assertEquals(2, h.getStartOffset());
    assertEquals(2, h.getEndOffset());
  }

  @Test
  public void testAnotherIdenticalPersistentHighlighterDoesntChangeUpdate() {
    Document document = new DocumentImpl("\n\n\n");
    MarkupModelEx model = (MarkupModelEx)DocumentMarkupModel.forDocument(document, projectFixture.get(), true);
    RangeHighlighter h1 = model.addPersistentLineHighlighter(null, 2, 0);
    RangeHighlighter h2 = model.addPersistentLineHighlighter(null, 2, 0);

    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.deleteString(1, 2));
    assertTrue(h1.isValid());
    assertEquals(1, h1.getStartOffset());
    assertEquals(1, h1.getEndOffset());
    assertTrue(h2.isValid());
    assertEquals(1, h2.getStartOffset());
    assertEquals(1, h2.getEndOffset());

    h2.dispose();
    assertTrue(h1.isValid());
    assertEquals(1, h1.getStartOffset());
    assertEquals(1, h1.getEndOffset());
    assertFalse(h2.isValid());

    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.replaceString(0, 2, " \n\n "));
    assertTrue(h1.isValid());
    assertEquals(2, h1.getStartOffset());
    assertEquals(2, h1.getEndOffset());
  }

  public static class TestAnnotator implements Annotator {
    @Override
    public void annotate(@NotNull PsiElement element, @NotNull AnnotationHolder holder) {
      if (element instanceof PsiFile) {
        holder.newSilentAnnotation(HighlightSeverity.INFORMATION).create();
      }
    }
  }
}
