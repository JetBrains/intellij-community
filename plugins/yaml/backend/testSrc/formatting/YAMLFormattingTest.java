// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.yaml.formatting;

import com.intellij.application.options.CodeStyle;
import com.intellij.openapi.application.ex.PathManagerEx;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.LogicalPosition;
import com.intellij.openapi.project.Project;
import com.intellij.psi.codeStyle.CodeStyleManager;
import com.intellij.psi.codeStyle.CommonCodeStyleSettings;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.yaml.YAMLLanguage;
import org.jetbrains.yaml.formatter.YAMLCodeStyleSettings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.util.function.Consumer;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

/**
 * Format of the tests: test{AnswerName}_{source}
 * Answer files: {source}.{answerName}.txt
 * Source files: {source}.yml
 */
@TestApplication
public class YAMLFormattingTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  private String getTestDataPath() {
    return PathManagerEx.getCommunityHomePath() + "/plugins/yaml/backend/testData/org/jetbrains/yaml/formatting/data/";
  }

  @Test
  public void testSample_default() {
    doWholeFileTest();
  }

  @Test
  public void testSample_disableReformattingLineBreaks() {
    doWholeFileTest(() -> getCommonSettings().KEEP_LINE_BREAKS = false);
  }

  @Test
  public void testSample_indent4() {
    doWholeFileTest(() -> getCommonSettings().getIndentOptions().INDENT_SIZE = 4);
  }

  @Test
  public void testSample_alignColon() {
    doWholeFileTest(() -> getCustomSettings().ALIGN_VALUES_PROPERTIES = YAMLCodeStyleSettings.ALIGN_ON_COLON);
  }

  //TODO: implement different align strategies
  @Test
  public void testSample_alignValue() {
    doWholeFileTest(() -> getCustomSettings().ALIGN_VALUES_PROPERTIES = YAMLCodeStyleSettings.ALIGN_ON_VALUE);
  }

  @Test
  public void testSample_indentSequenceValue() {
    doWholeFileTest(() -> getCustomSettings().INDENT_SEQUENCE_VALUE = true);
  }

  @Test
  public void testSample_sequenceOnNewLine() {
    doWholeFileTest(() -> getCustomSettings().SEQUENCE_ON_NEW_LINE = true);
  }

  @Test
  public void testSample_blockMappingOnNewLine() {
    doWholeFileTest(() -> getCustomSettings().BLOCK_MAPPING_ON_NEW_LINE = true);
  }

  @Test
  public void testJsonStyle_default() {
    doWholeFileTest();
  }

  @Test
  public void testSeveralDocuments_default() {
    doWholeFileTest();
  }

  @Test
  public void testMapAsRoot() {
    doWholeFileTest();
  }

  @Test
  public void testSecondItem_1() {
    doPartialReformatTest(2, 3);
  }

  @Test
  public void testSecondItem_2() {
    doPartialReformatTest(6, 7);
  }

  @Test
  public void testSecondItem_3() {
    doPartialReformatTest(10, 11);
  }

  @Test
  public void testPartialFormattingBugIdea197964() {
    doPartialReformatTest(7, 8);
  }

  @Test
  public void testComments_default() {
    doWholeFileTest();
  }

  @Test
  public void testComments_indentSequenceValue() {
    doWholeFileTest(() -> getCustomSettings().INDENT_SEQUENCE_VALUE = true);
  }

  @Test
  public void testSpaces_default() {
    doWholeFileTest();
  }

  @Test
  public void testSpaces_colon() {
    doWholeFileTest(() -> getCustomSettings().SPACE_BEFORE_COLON = true);
  }

  @Test
  public void testSpaces_brackets() {
    doWholeFileTest(() -> getCommonSettings().SPACE_WITHIN_BRACKETS = false);
  }

  @Test
  public void testSpaces_braces() {
    doWholeFileTest(() -> getCommonSettings().SPACE_WITHIN_BRACES = false);
  }

  /**
   * Hey! If you made this test fail, you probably finally fixed <a href="https://youtrack.jetbrains.com/issue/IDEA-331479">this formatting</a> issue!
   * If you indeed did, please revert this entire commit and get my hacky solution out of this repo!
   */
  @Test
  public void testEmptyTrailingSequenceItemTrailingWhitespaceHasNotYetBeenFixed() {
    doWholeFileTest();
  }

  @Test
  public void testRegression21787() {
    doWholeFileTest();
  }

  @Test
  public void testParsingBug2() {
    doWholeFileTest();
  }
  
  @Test
  public void testAnchorRef() {
    doWholeFileTest();
  }

  @NotNull
  private CommonCodeStyleSettings getCommonSettings() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    return CodeStyle.getLanguageSettings(myFixture.getFile(), YAMLLanguage.INSTANCE);
  }

  @NotNull
  private YAMLCodeStyleSettings getCustomSettings() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    return CodeStyle.getCustomSettings(myFixture.getFile(), YAMLCodeStyleSettings.class);
  }

  private void doWholeFileTest() {
    doWholeFileTest(() -> {});
  }

  private void doWholeFileTest(Runnable configureOptions) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    doCommonTest(configureOptions, codeStyleManager -> codeStyleManager.reformat(myFixture.getFile()));
  }

  /** @param end last line is not included into reformat */
  private void doPartialReformatTest(int startLine, int endLine) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    doCommonTest(() -> {}, codeStyleManager -> {
      Editor editor = myFixture.getEditor();
      int start = editor.logicalPositionToOffset(new LogicalPosition(startLine, 0));
      int end   = editor.logicalPositionToOffset(new LogicalPosition(  endLine, 0));
      codeStyleManager.reformatRange(myFixture.getFile(), start, end);
    });
  }

  private void doCommonTest(@NotNull Runnable configureOptions, @NotNull Consumer<CodeStyleManager> reformat) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String testName = PlatformTestUtil.getTestName(testMethodName, true);
    int split = testName.indexOf('_');
    String source = split != -1 ? testName.substring(0, split) : testName;
    String resultName = testName.replace('_', '.');
    myFixture.configureByFile(source + ".yml");
    configureOptions.run();
    WriteCommandAction.runWriteCommandAction(null, () -> {
      CodeStyleManager codeStyleManager = CodeStyleManager.getInstance(myFixture.getProject());
      reformat.accept(codeStyleManager);
    });
    myFixture.checkResultByFile(resultName + ".txt");
  }
}
