// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.openapi.fileEditor.impl;

import com.intellij.application.options.CodeStyle;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class InconsistentLineSeparatorsTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  @BeforeEach
  void setUp() {
    codeInsightFixture.get().enableInspections(new InconsistentLineSeparatorsInspection());
  }

  @AfterEach
  void tearDown() {
    // invokeLater() in EncodingProjectManagerImpl.reloadAllFilesUnder()
    EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue());
  }

  @Test
  public void testMixedLineSeparators() throws IOException {
    String rawText = "abc\r\ndef\nghi";
    configureFromLiteralText("<warning descr=\"Line separators in the current file (\\n, \\r\\n) differ from the project defaults (\\n)\">" + rawText +"</warning>");

    CodeStyle.getSettings(projectFixture.get()).LINE_SEPARATOR = "\n";
    codeInsightFixture.get().checkHighlighting(true, false, false);
  }

  @Test
  public void testLineSeparatorsDifferentFromProjectDefault() throws IOException {
    String rawText = "abc\r\ndef\r\nghi";
    configureFromLiteralText("<warning descr=\"Line separators in the current file (\\r\\n) differ from the project defaults (\\n)\">" + rawText +"</warning>");

    CodeStyle.getSettings(projectFixture.get()).LINE_SEPARATOR = "\n";
    codeInsightFixture.get().checkHighlighting(true, false, false);
  }

  @Test
  public void testMustWarnAboutMixedSeparatorsEvenWhenTheDetectedLineSeparatorIsProject() throws IOException {
    String rawText = "abc\rdef\ndef\ndef\nghi";
    configureFromLiteralText("<warning descr=\"Line separators in the current file (\\n, \\r) differ from the project defaults (\\n)\">" + rawText +"</warning>");
    assertEquals("\n", codeInsightFixture.get().getFile().getVirtualFile().getDetectedLineSeparator());

    CodeStyle.getSettings(projectFixture.get()).LINE_SEPARATOR = "\n";
    codeInsightFixture.get().checkHighlighting(true, false, false);
  }

  @Test
  public void testMustNotWarnAboutOneLiners() throws IOException {
    String rawText = "abc";
    configureFromLiteralText(rawText);
    CodeStyle.getSettings(projectFixture.get()).LINE_SEPARATOR = "\n";
    codeInsightFixture.get().checkHighlighting(true, false, false);
  }


  private void configureFromLiteralText(@NotNull String rawText) throws IOException {
    PsiFile file = codeInsightFixture.get().configureByText("text.txt", StringUtil.convertLineSeparators(rawText));
    WriteAction.runAndWait(() -> file.getVirtualFile().setBinaryContent(rawText.getBytes(StandardCharsets.UTF_8)));
  }
}
