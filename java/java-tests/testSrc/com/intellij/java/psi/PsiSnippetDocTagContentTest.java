// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.psi;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.impl.source.javadoc.PsiSnippetDocTagImpl;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public final class PsiSnippetDocTagContentTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture();
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);

  private static final String TEXT = """
    /**
     * {@snippet :
     *   if (a) {
     *     b();
     *   }
     * }
     */
    class A {}""";

  @Test
  public void testContentRangesStayCachedUntilThePsiChanges() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("A.java", TEXT);
    List<TextRange> first = ReadAction.computeBlocking(() -> snippet().getContentRanges());
    ReadAction.runBlocking(() -> assertSame(first, snippet().getContentRanges()));

    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
      Document document = myFixture.getEditor().getDocument();
      document.insertString(document.getText().indexOf("b();"), "c(); ");
      PsiDocumentManager.getInstance(myFixture.getProject()).commitDocument(document);
    });

    ReadAction.runBlocking(() -> {
      List<TextRange> second = snippet().getContentRanges();
      assertNotSame(first, second);
      assertEquals("  c(); b();\n", second.get(1).substring(snippet().getText()));
    });
  }

  @Test
  public void testDecodeTakesTheLinesInsideTheRange() {
    codeInsightFixture.get().configureByText("A.java", TEXT);
    ReadAction.runBlocking(() -> {
      PsiSnippetDocTagImpl snippet = snippet();
      List<TextRange> ranges = snippet.getContentRanges();
      assertEquals(List.of("if (a) {\n", "  b();\n", "}"), ranges.stream().map(range -> range.substring(snippet.getText())).toList());

      assertEquals("if (a) {\n  b();\n}", decode(snippet, new TextRange(ranges.getFirst().getStartOffset(), ranges.getLast().getEndOffset())));
      assertEquals("  b();\n", decode(snippet, ranges.get(1)));
      assertEquals("  b();\n}", decode(snippet, new TextRange(ranges.get(1).getStartOffset(), ranges.get(2).getEndOffset())));
    });
  }

  @Test
  public void testDecodeOfARangeWithoutAWholeLineFails() {
    codeInsightFixture.get().configureByText("A.java", TEXT);
    ReadAction.runBlocking(() -> {
      PsiSnippetDocTagImpl snippet = snippet();
      TextRange line = snippet.getContentRanges().get(1);
      StringBuilder out = new StringBuilder();
      assertFalse(snippet.createLiteralTextEscaper().decode(new TextRange(line.getStartOffset() + 1, line.getEndOffset()), out));
      assertThat(out.toString()).isEmpty();
    });
  }

  private @NotNull PsiSnippetDocTagImpl snippet() {
    return PsiTreeUtil.findChildOfType(codeInsightFixture.get().getFile(), PsiSnippetDocTagImpl.class);
  }

  private static @NotNull String decode(@NotNull PsiSnippetDocTagImpl snippet, @NotNull TextRange range) {
    StringBuilder out = new StringBuilder();
    assertTrue(snippet.createLiteralTextEscaper().decode(range, out));
    return out.toString();
  }
}
