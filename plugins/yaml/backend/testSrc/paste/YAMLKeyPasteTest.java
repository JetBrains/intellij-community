// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.yaml.paste;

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
import org.jetbrains.annotations.Nullable;
import org.jetbrains.yaml.smart.YAMLEditorOptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.awt.datatransfer.StringSelection;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

/**
 * These tests check the paste if config keys sequence
 * <p/>
 * Note: some tests have different insert string to check regexp pattern
 */
@TestApplication
public class YAMLKeyPasteTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  private String getTestDataPath() {
    return PathManagerEx.getCommunityHomePath() + "/plugins/yaml/backend/testData/org/jetbrains/yaml/paste/data/";
  }

  @Test
  public void testPasteKeysInStart1() {
    doTest("next.subKey:");
  }

  @Test
  public void testPasteKeysInStart2() {
    doTest("next.subKey");
  }

  @Test
  public void testPasteKeysInMiddle1() {
    doTest("next.subKey:  ");
  }

  @Test
  public void testPasteKeysInMiddle2() {
    doTest("next.subKey");
  }

  @Test
  public void testPasteKeysInMiddleWithAnchor() {
    doTest("next.subKey");
  }

  @Test
  public void testPasteKeysInEnd() {
    doTest("next.subKey");
  }

  @Test
  public void testPasteKeysAtEOF1() {
    doTest("next.subKey");
  }

  @Test
  public void testPasteKeysAtEOF2() {
    doTest("next.subKey");
  }

  @Test
  public void testPasteKeysAtEOF3() {
    doTest("next.subKey");
  }

  @Test
  public void testPasteKeysAtEOF4() {
    doTest("next.subKey");
  }

  @Test
  public void testDoNotPasteKeysInPlainScalar() {
    doTest("next.subKey");
  }

  @Test
  public void testDoNotPasteKeysInsideKey() {
    doTest("next.subKey");
  }

  @Test
  public void testDoNotPasteKeysWithBadPattern() {
    doTest("some strange text");
  }

  @Test
  public void testDoNotPasteKeysWithBadPattern2() {
    doTest("some. strange. text", "simple.before.yml");
  }

  // Ambiguity in dot splitting
  @Test
  public void testDoNotPasteKeysWithBadPattern3() {
    doTest("some.strange..text", "simple.before.yml");
  }

  @Test
  public void testDoNotPasteKeysWithBadPattern4() {
    doTest("'quoted.string'", "simple.before.yml");
  }

  @Test
  public void testDoNotPasteKeysWithBadPattern5() {
    doTest("\"quoted.string\"", "simple.before.yml");
  }

  @Test
  public void testDoNotPasteArrayAsKeys() {
    doTest("[x.y]", "simple.before.yml");
  }

  // It is disputable behaviour
  @Test
  public void testDoNotPasteKeysForOneWord() {
    doTest("word");
  }

  @Test
  public void testPasteKeysWithExistedPrefix() {
    doTest("next.subKey");
  }

  @Test
  public void testPasteKeysWithNoChange() {
    doTest("next.subKey");
  }

  @Test
  public void testDoNotPasteKeysInSequenceNode() {
    doTest("next.subKey");
  }

  @Test
  public void testPasteKeysWithStringKeys() {
    doTest("'|'.\">\"", "simple.before.yml");
  }

  // It is disputable behaviour
  @Test
  public void testPasteKeysInEmptyKeyValue() {
    doTest("next.subKey");
  }

  // It is disputable behaviour
  @Test
  public void testPasteKeysInEmptyKeyValue2() {
    doTest("next.subKey");
  }

  // It is disputable behaviour
  @Test
  public void testPasteKeysWithStrangeSymbols1() {
    doTest("workspace{w1}/next.^sub[Key]*(%magic%)");
  }

  // It is disputable behaviour
  @Test
  public void testPasteKeysWithLeadingDot() {
    doTest(".leading.subKey");
  }

  @Test
  public void testDoNotPasteWithOptionDisabled() {
    assert YAMLEditorOptions.getInstance().isUseSmartPaste();
    try {
      YAMLEditorOptions.getInstance().setUseSmartPaste(false);
      doTest("next.subKey");
    }
    finally {
      YAMLEditorOptions.getInstance().setUseSmartPaste(true);
    }
  }

  @Test
  public void testPasteLongKeySequenceAtEOF() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    var longKey = "1".repeat(100_000);
    myFixture.configureByText("test.yml", "top:\n  first: value1\n<caret>");
    CopyPasteManager.getInstance().setContents(new StringSelection("1." + longKey));
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_PASTE);
    myFixture.checkResult("top:\n  first: value1\n1:\n  " + longKey + ":<caret>");
  }

  @Test
  public void testPasteLongKeySequenceIntoQuotedValue() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    var pasteText = "1." + "1".repeat(100_000);
    myFixture.configureByText("test.yml", "key: \"<caret>\"");
    CopyPasteManager.getInstance().setContents(new StringSelection(pasteText));
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_PASTE);
    myFixture.checkResult("key: \"" + pasteText + "<caret>\"");
  }

  private void doTest(@NotNull String pasteText) {
    doTest(pasteText, null);
  }

  private void doTest(@NotNull String pasteText, @Nullable String inputName) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String testName = PlatformTestUtil.getTestName(testMethodName, true);
    String fileName = ObjectUtils.notNull(StringUtil.substringBefore(testName, "_"), testName);
    myFixture.configureByFile(StringUtil.notNullize(inputName, fileName + ".before.yml"));
    CopyPasteManager.getInstance().setContents(new StringSelection(pasteText));
    myFixture.performEditorAction(IdeActions.ACTION_EDITOR_PASTE);
    myFixture.checkResultByFile(fileName + ".after.yml");
  }
}