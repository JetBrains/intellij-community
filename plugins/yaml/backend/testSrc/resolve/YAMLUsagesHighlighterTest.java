// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.yaml.resolve;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.ex.PathManagerEx;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.editor.colors.EditorColors;
import com.intellij.openapi.editor.colors.EditorColorsManager;
import com.intellij.openapi.editor.colors.EditorColorsScheme;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

@TestApplication
public class YAMLUsagesHighlighterTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  private String getTestDataPath() {
    return PathManagerEx.getCommunityHomePath() + "/plugins/yaml/backend/testData/org/jetbrains/yaml/resolve/data/";
  }

  @Test
  public void testAnchorsAndAliases() {
    doTest();
  }

  // TODO: It is copy-paste from puppet plug-in. Extract it to common utility class!
  private void doTest() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String testName = PlatformTestUtil.getTestName(testMethodName, true);
    RangeHighlighter[] ranges = EdtTestUtil.runInEdtAndGet(() -> myFixture.testHighlightUsages(testName + ".yml"));

    EditorColorsScheme scheme = EditorColorsManager.getInstance().getGlobalScheme();
    TextAttributes readAttributes = scheme.getAttributes(EditorColors.SEARCH_RESULT_ATTRIBUTES);
    TextAttributes writeAttributes = scheme.getAttributes(EditorColors.WRITE_SEARCH_RESULT_ATTRIBUTES);
    StringBuilder result = new StringBuilder();

    Editor editor = myFixture.getEditor();

    List<RangeHighlighter> highlighters = Arrays.asList(ranges);
    ContainerUtil.sort(highlighters, Comparator.comparingInt(RangeMarker::getStartOffset));

    ReadAction.runBlocking(() -> {
      for (RangeHighlighter highlighter : highlighters) {
        String usageType;
        TextAttributes attributes = highlighter.getTextAttributes(null);

        if (attributes == null) {
          continue;
        }
        else if (attributes.equals(readAttributes)) {
          usageType = "read usage";
        }
        else if (attributes.equals(writeAttributes)) {
          usageType = "write usage";
        }
        else {
          continue;
        }

        TextRange range = highlighter.getTextRange();
        CharSequence text = highlighter.getDocument().getCharsSequence();
        result
          .append(editor.offsetToLogicalPosition(range.getStartOffset()))
          .append(" - '")
          .append(range.subSequence(text))
          .append("': ")
          .append(usageType)
          .append("\n")
        ;
      }
    });

    PlatformTestUtil.assertSameLinesWithFile(getTestDataPath() + testName + ".highlight.txt", result.toString());
  }
}
