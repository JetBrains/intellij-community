// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.yaml.editing;

import com.intellij.application.options.CodeStyle;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.application.ex.PathManagerEx;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ObjectUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.yaml.formatter.YAMLCodeStyleSettings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

@TestApplication
public class YAMLTypingTest {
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
  public void testEmptyValue() {
    doTest("\n");
  }

  @Test
  public void testNewValue() {
    doTest("\n");
  }

  @Test
  public void testEmptySequenceItem() {
    doTest("\n");
  }

  @Test
  public void testNewIndentedSequenceItem_indentedSequence() {
    doTestForSettings("\n", true, false);
  }

  @Test
  public void testNewIndentedSequenceItem_sameIndent() {
    doTestForSettings("\n", false, false);
  }

  @Test
  public void testNewIndentedAutoHyphen_indentedSequence() {
    doTestForSettings("\n", true, true);
  }

  @Test
  public void testNewIndentedAutoHyphen_sameIndent() {
    doTestForSettings("\n", false, true);
  }

  @Test
  public void testNewSequenceItemZeroIndent_indentedSequence() {
    doTestForSettings("\n", true, false);
  }

  @Test
  public void testNewSequenceItemZeroIndent_sameIndent() {
    doTestForSettings("\n", false, false);
  }

  @Test
  public void testNewZeroIndentAutoHyphen_indentedSequence() {
    doTestForSettings("\n", true, true);
  }

  @Test
  public void testNewZeroIndentAutoHyphen_sameIndent() {
    doTestForSettings("\n", false, true);
  }

  @Test
  public void testEmptyInlinedValue() {
    doTest("\n");
  }

  @Test
  public void testBeginBlockScalar() {
    doTest("\n");
  }

  @Test
  public void testContinueBlockScalar() {
    doTest("\n");
  }

  @Test
  public void testRegressionRuby21808() {
    doTestForSettings("\n", false, false);
  }

  @Test
  public void testRegressionIjpl64483() {
    doTestForSettings("\n\n", false, true);
  }

  @Test
  public void testPreserveDedent() {
    doTest("\n");
  }

  @Test
  public void testPreserveDedentAfterInlinedMap() {
    doTest("\n");
  }

  @Test
  public void testBracket() {
    doTest("[");
  }

  @Test
  public void testBrace() {
    doTest("{");
  }

  @Test
  public void testBackspaceTopLevelBracket() {
    doBackspaceTest();
  }

  @Test
  public void testBackspaceInternalBracket() {
    doBackspaceTest();
  }

  @Test
  public void testBackspaceTopLevelBrace() {
    doBackspaceTest();
  }

  @Test
  public void testBackspaceInternalBrace() {
    doBackspaceTest();
  }

  @Test
  public void testRemoveHyphenOnEnterInTheMiddleItem() {
    doTest("\n");
  }

  @Test
  public void testRemoveHyphenOnEnterInTheLastItem() {
    doTest("\n");
  }

  @Test
  public void testRemoveHyphenOnEnterInTheLastItemWithoutIndent() {
    doTest("\n");
  }

  @Test
  public void testRemoveHyphenOnEnterInTheLastItemWithDeepIndent() {
    doTest("\n");
  }

  @Test
  public void testRemoveHyphenOnEnterInTheLastItemInDeepObject() {
    doTest("\n");
  }

  @Test
  public void testDoNotInsertHyphen() {
    doTest("\n");
  }

  @Test
  public void testAutoDecreaseHyphenIndent() {
    doTestForSettings("- ", false, true);
  }

  @Test
  public void testAutoIncreaseHyphenIndent() {
    doTestForSettings("- ", true, true);
  }

  @Test
  public void testDoNotChangeHyphenIndent1() {
    doTest("- ");
  }

  @Test
  public void testDoNotChangeHyphenIndent2() {
    doTest("- ");
  }

  private void doTest(@NotNull String insert) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    doTest(() -> myFixture.type(insert));
  }

  private void doBackspaceTest() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    doTest(() -> myFixture.performEditorAction(IdeActions.ACTION_EDITOR_BACKSPACE));
  }

  private void doTest(@NotNull Runnable actions) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String testName = PlatformTestUtil.getTestName(testMethodName, true);
    myFixture.configureByFile(testName + ".before.yml");
    actions.run();
    myFixture.checkResultByFile(testName + ".after.yml");
  }

  private void doTestForSettings(@NotNull String insert, boolean indentSequenceVal, boolean autoHyphen) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String testName = PlatformTestUtil.getTestName(testMethodName, true);
    String fileName = ObjectUtils.notNull(StringUtil.substringBefore(testName, "_"), testName);
    myFixture.configureByFile(fileName + ".before.yml");

    boolean backupIndentSequenceVal = getCustomSettings().INDENT_SEQUENCE_VALUE;
    getCustomSettings().INDENT_SEQUENCE_VALUE = indentSequenceVal;

    boolean backupAutoHyphen = getCustomSettings().AUTOINSERT_SEQUENCE_MARKER;
    getCustomSettings().AUTOINSERT_SEQUENCE_MARKER = autoHyphen;

    myFixture.type(insert);
    myFixture.checkResultByFile(fileName + ".after.yml");

    getCustomSettings().INDENT_SEQUENCE_VALUE = backupIndentSequenceVal;
    getCustomSettings().AUTOINSERT_SEQUENCE_MARKER = backupAutoHyphen;
  }

  @NotNull
  private YAMLCodeStyleSettings getCustomSettings() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    return CodeStyle.getCustomSettings(myFixture.getFile(), YAMLCodeStyleSettings.class);
  }
}
