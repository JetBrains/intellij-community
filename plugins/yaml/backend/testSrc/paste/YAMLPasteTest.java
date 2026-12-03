// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.yaml.paste;

import com.intellij.codeInsight.CodeInsightSettings;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.application.ex.PathManagerEx;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ObjectUtils;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.awt.datatransfer.StringSelection;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

/**
 * Test methods have format: <testname>_<suffix>.
 * Suffix is used to distinguish tests with the same `before` and `after` states but with different insertion (with and without indent).
 */
public abstract class YAMLPasteTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  private static final String ZERO_INDENT_SAMPLE = """
    key1:
      subKey: val1

    key2: val2""";

  private static final String INDENTED_SAMPLE = """
      key1:
        subKey: val1

      key2: val2\
    """;

  private static final String EMPTY_LINES_SAMPLE = """



    """;

  private final int myReformatOnPaste;

  private int myDefaultReformatOnPaste = CodeInsightSettings.INDENT_EACH_LINE;

  private String testMethodName;

  YAMLPasteTest(int paste) {
    myReformatOnPaste = paste;
  }

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
    myDefaultReformatOnPaste = CodeInsightSettings.getInstance().REFORMAT_ON_PASTE;
    CodeInsightSettings.getInstance().REFORMAT_ON_PASTE = myReformatOnPaste;
  }

  @AfterEach
  void tearDown() {
    CodeInsightSettings.getInstance().REFORMAT_ON_PASTE = myDefaultReformatOnPaste;
  }

  private static String getTestDataPath() {
    return PathManagerEx.getCommunityHomePath() + "/plugins/yaml/backend/testData/org/jetbrains/yaml/paste/data/";
  }

  @Test
  public void testOneLinePaste() {
    doTest(" middle");
  }

  @Test
  public void testPasteValue_zeroIndent() {
    doTest(ZERO_INDENT_SAMPLE);
  }

  @Test
  public void testPasteValue_indented() {
    doTest(INDENTED_SAMPLE);
  }

  @Test
  public void testPasteValue_empty() {
    doTest(EMPTY_LINES_SAMPLE, ".empty");
  }

  @Test
  public void testPasteLines() {
    doTest(INDENTED_SAMPLE);
  }

  @Test
  public void testPasteLinesIntoSequence() {
    doTest("line1\nline2\nline3");
  }
  @Test
  public void testPasteLinesIntoSequence_alreadyPrefixed() {
    doTest("line1\n- line2\n- line3");
  }
  @Test
  public void testPasteLinesIntoSequence_allPrefixed() {
    doTest("- line1\n- line2\n- line3");
  }

  @Test
  public void testPasteLinesIntoEmptySequenceItem_oneLine() {
    doTest("- item", ".oneLine");
  }

  @Test
  public void testPasteLinesIntoEmptySequenceItem_oneLineDashWithoutSpace() {
    doTest("-item", ".oneLineDashWithoutSpace");
  }
  @Test
  public void testPasteLinesIntoEmptySequenceItem_severalLines() {
    doTest("- item1\n- item2\n- item3", ".severalLines");
  }

  @Test
  public void testPasteLinesIntoEmptySequenceItem_severalLinesDashesWithoutSpaces() {
    doTest("-item1\n-item2\n-item3", ".severalLinesDashesWithoutSpaces");
  }

  @Test
  public void testPasteLinesIntoEmptySequenceItem_severalLinesSomeWithoutDashes() {
    doTest("- item1\nitem2\n- item3", ".severalLinesSomeWithoutDashes");
  }

  @Test
  public void testPasteLinesIntoNonEmptySequenceItem_oneLine() {
    doTest("- item", ".oneLine");
  }

  @Test
  public void testPasteLinesIntoNonEmptySequenceItem_oneLineDashWithoutSpace() {
    doTest("-item", ".oneLineDashWithoutSpace");
  }
  @Test
  public void testPasteLinesIntoNonEmptySequenceItem_severalLines() {
    doTest("- item1\n- item2\n- item3", ".severalLines");
  }

  @Test
  public void testPasteLinesIntoNonEmptySequenceItem_severalLinesDashesWithoutSpaces() {
    doTest("-item1\n-item2\n-item3", ".severalLinesDashesWithoutSpaces");
  }

  @Test
  public void testPasteLinesIntoNonEmptySequenceItem_severalLinesSomeWithoutDashes() {
    doTest("- item1\nitem2\n- item3", ".severalLinesSomeWithoutDashes");
  }

  @Test
  public void testPasteLinesIntoNonEmptySequenceItemInTheEnd_oneLine() {
    doTest("- item", ".oneLine");
  }

  @Test
  public void testPasteLinesIntoNonEmptySequenceItemInTheEnd_oneLineDashWithoutSpace() {
    doTest("-item", ".oneLineDashWithoutSpace");
  }

  @Test
  public void testPasteLinesIntoNonEmptySequenceItemInTheEnd_severalLines() {
    doTest("- item1\n- item2\n- item3", ".severalLines");
  }

  @Test
  public void testPasteLinesIntoNonEmptySequenceItemInTheEnd_severalLinesDashesWithoutSpaces() {
    doTest("-item1\n-item2\n-item3", ".severalLinesDashesWithoutSpaces");
  }

  @Test
  public void testPasteLinesIntoNonEmptySequenceItemInTheEnd_severalLinesSomeWithoutDashes() {
    doTest("- item1\nitem2\n- item3", ".severalLinesSomeWithoutDashes");
  }

  @Test
  public void testPasteLinesIntoNonEmptySequenceItemInTheEndAfterSpace_oneLine() {
    doTest("- item", ".oneLine");
  }

  @Test
  public void testPasteLinesIntoNonEmptySequenceItemInTheEndAfterSpace_oneLineDashWithoutSpace() {
    doTest("-item", ".oneLineDashWithoutSpace");
  }

  @Test
  public void testPasteLinesIntoNonEmptySequenceItemInTheEndAfterSpace_severalLines() {
    doTest("- item1\n- item2\n- item3", ".severalLines");
  }

  @Test
  public void testPasteLinesIntoNonEmptySequenceItemInTheEndAfterSpace_severalLinesDashesWithoutSpaces() {
    doTest("-item1\n-item2\n-item3", ".severalLinesDashesWithoutSpaces");
  }

  @Test
  public void testPasteLinesIntoNonEmptySequenceItemInTheEndAfterSpace_severalLinesSomeWithoutDashes() {
    doTest("- item1\nitem2\n- item3", ".severalLinesSomeWithoutDashes");
  }

  @Test
  public void testPasteLinesIntoSequenceItemWithDashInside() {
    doTest("- item1\n- item2\n- item3");
  }

  @Test
  public void testPasteLinesIntoFilledSequence() {
    doTest("just-text");
  }

  @Test
  public void testPasteItem_zeroIndent() {
    doTest(ZERO_INDENT_SAMPLE);
  }

  @Test
  public void testPasteItem_indented() {
    doTest(INDENTED_SAMPLE);
  }

  @Test
  public void testPasteItem_empty() {
    doTest(EMPTY_LINES_SAMPLE, ".empty");
  }

  @Test
  public void testPasteWithReplace_zeroIndent() {
    doInsertTest(ZERO_INDENT_SAMPLE);
  }

  @Test
  public void testPasteWithReplace_indented() {
    doInsertTest(INDENTED_SAMPLE);
  }

  @Test
  public void testPasteAsPlainAfterValue() {
    doTest("\n" + ZERO_INDENT_SAMPLE);
  }

  @Test
  public void testPasteAsPlainInsideValue() {
    doTest("\n" + ZERO_INDENT_SAMPLE);
  }

  @Test
  public void testPasteValueBeforeKey_zeroIndent() {
    doTest(ZERO_INDENT_SAMPLE + "\n");
  }

  @Test
  public void testPasteValueBeforeKey_indented() {
    doTest(INDENTED_SAMPLE + "\n");
  }

  @Test
  public void testPasteValueInsideIndent_zeroIndent() {
    doTest(ZERO_INDENT_SAMPLE + "\n");
  }

  @Test
  public void testPasteValueInsideIndent_indented() {
    doTest(INDENTED_SAMPLE + "\n");
  }

  @Test
  public void testPasteValueBeforeComment_zeroIndent() {
    doTest(ZERO_INDENT_SAMPLE);
  }

  @Test
  public void testPasteValueBeforeComment_indented() {
    doTest(INDENTED_SAMPLE);
  }

  private void doTest(@NotNull String insert) {
    doTest(insert, "");
  }

  private void doInsertTest(@NotNull String insert) {
    doTest(insert, "", true);
  }

  private void doTest(@NotNull String insert, @NotNull String resultSuffix) {
    doTest(insert, resultSuffix, false);
  }

  private void doTest(@NotNull String insert, @NotNull String resultSuffix, boolean selectWord) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String testName = PlatformTestUtil.getTestName(testMethodName, true);
    String fileName = ObjectUtils.notNull(StringUtil.substringBefore(testName, "_"), testName);
    myFixture.configureByFile(fileName + ".before.yml");
    CopyPasteManager.getInstance().setContents(new StringSelection(insert));
    if (selectWord) {
      myFixture.performEditorAction(IdeActions.ACTION_EDITOR_SELECT_WORD_AT_CARET);
    }
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_PASTE);
    myFixture.checkResultByFile(fileName + resultSuffix + ".after.yml");
  }

  @TestApplication
  public static class YAMLPasteNoReformatTest extends YAMLPasteTest {
    public YAMLPasteNoReformatTest() {
      super(CodeInsightSettings.NO_REFORMAT);
    }
  }

  @TestApplication
  public static class YAMLPasteIndentBlockTest extends YAMLPasteTest {
    public YAMLPasteIndentBlockTest() {
      super(CodeInsightSettings.INDENT_BLOCK);
    }
  }

  @TestApplication
  public static class YAMLPasteIndentEachLineTest extends YAMLPasteTest {
    public YAMLPasteIndentEachLineTest() {
      super(CodeInsightSettings.INDENT_EACH_LINE);
    }
  }

  @TestApplication
  public static class YAMLPasteReformatBlockTest extends YAMLPasteTest {
    public YAMLPasteReformatBlockTest() {
      super(CodeInsightSettings.REFORMAT_BLOCK);
    }
  }
}
