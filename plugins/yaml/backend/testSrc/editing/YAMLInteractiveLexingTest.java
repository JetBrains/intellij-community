// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.yaml.editing;

import com.intellij.openapi.application.ex.PathManagerEx;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.highlighter.EditorHighlighter;
import com.intellij.openapi.editor.highlighter.HighlighterIterator;
import com.intellij.openapi.project.Project;
import com.intellij.psi.tree.IElementType;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** Test interactive lexing in highlight while typing */
@TestApplication
public class YAMLInteractiveLexingTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  private String getTestDataPath() {
    return PathManagerEx.getCommunityHomePath() + "/plugins/yaml/backend/testData/org/jetbrains/yaml/editing/data/";
  }

  @Test
  public void testChangeOfBlockScalarValueInInlineMap() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    setUpFile();
    String firstPass = tokenList();
    myFixture.type("n");
    String secondPass = tokenList();
    assertEquals(firstPass, secondPass);
  }

  private void setUpFile() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String testName = PlatformTestUtil.getTestName(testMethodName, true);
    myFixture.configureByFile(testName + ".yml");
  }

  @NotNull
  private String tokenList() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    Editor editor = myFixture.getEditor();

    EditorHighlighter highlighter = editor.getHighlighter();
    StringBuilder result = new StringBuilder();

    for (HighlighterIterator it = highlighter.createIterator(0); !it.atEnd(); it.advance()) {
      IElementType type = it.getTokenType();
      result.append(type.toString());
      result.append('\n');
    }
    return result.toString();
  }
}
