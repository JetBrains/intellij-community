// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.yaml.psiModification;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.ex.PathManagerEx;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.yaml.YAMLElementGenerator;
import org.jetbrains.yaml.YAMLUtil;
import org.jetbrains.yaml.psi.YAMLFile;
import org.jetbrains.yaml.psi.YAMLKeyValue;
import org.jetbrains.yaml.psi.YAMLMapping;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.util.Map;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class YAMLMappingModificationTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  private String getTestDataPath() {
    return PathManagerEx.getCommunityHomePath() + "/plugins/yaml/backend/testData/org/jetbrains/yaml/psiModification/data/";
  }

  // TODO make

  @Test
  public void testCreateKeyInEmptyFile() {
    doMappingTest("key", "value");
  }
  
  @Test
  public void testCreateSecondTopLevelKey() {
    doMappingTest("key2", "value2");
  }

  @Test
  public void testCreateSecondTopLevelKeyWithTailLines() {
    doMappingTest("key2", "value2");
  }

  @Test
  public void testReplaceTopLevelKey() {
    doMappingTest("key", "value2");
  }
  
  @Test
  public void testCreateSecondKeyLevelTwo() {
    doMappingTest("key", "value");
  }

  @Test
  public void testCreateSecondKeyLevelTwoWithTailLines() {
    doMappingTest("key", "value");
  }

  @Test
  public void testCreateSecondKeyLevelTwoWithComment() {
    doMappingTest("key", "value");
  }

  @Test
  public void testCreateSecondKeyLevelTwoCompact() {
    doMappingTest("key", "value");
  }

  @Test
  public void testDeleteKeyInEmptyFile() {
    doDeleteTest();
  }

  @Test
  public void testDeleteKeyInFirstLine() {
    doDeleteTest();
  }

  @Test
  public void testDeleteKeyInInvalidSyntax() {
    doDeleteTest();
  }

  @Test
  public void testDeleteKeyInLastLine() {
    doDeleteTest();
  }

  @Test
  public void testDeleteKeyInNestedMapping() {
    doDeleteTest();
  }

  @Test
  public void testDeleteKeyInNestedMappingWithComment() {
    doDeleteTest();
  }

  @Test
  public void testDeleteKeyWithCommentOnNextLine() {
    doDeleteTest();
  }

  @Test
  public void testDeleteKeyWithCommentOnPreviousLine() {
    doDeleteTest();
  }

  @Test
  public void testDeleteKeyWithCommentOnSameLine() {
    doDeleteTest();
  }

  @Test
  public void testReplaceValueScalarScalar() {
    doValueTest("newValue");
  }
  
  @Test
  public void testReplaceValueCompoundScalar() {
    doValueTest("newValue");
  }
  
  @Test
  public void testReplaceValueScalarCompound() {
    doValueTest("""
                  someKey:
                  - bla
                  - bla""");
  }
  
  @Test
  public void testSetValueScalar() {
    doValueTest("newValue");
  }

  @Test
  public void testSetValueScalarWithSpaceBeforeColon() {
    doValueTest("newValue");
  }

  @Test
  public void testSetValueCompound() {
    doValueTest("""
                  someKey:
                  - bla
                  - bla""");
  }

  @Test
  public void testGenerateValueCompoundSequence() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    YAMLElementGenerator yamlGenerator = YAMLElementGenerator.getInstance(myFixture.getProject());
    String sequenceText = ReadAction.computeBlocking(() -> {
      YAMLKeyValue sequence = yamlGenerator.createYamlKeyValueWithSequence(
        "someKey",
        Map.of("abl", "1", "blah", "2", "acl", "3")
      );
      return sequence.getText();
    });
    assertEquals("""
                         someKey:
                           abl: 1
                           acl: 3
                           blah: 2""", sequenceText);
  }

  @Test
  public void testSetValueCompoundSequence() {
    doValueTest("""
                         someKey:
                           abl: 1
                           acl: 3
                           blah: 2""");
  }


  private void doValueTest(final String valueText) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(PlatformTestUtil.getTestName(testMethodName, true) + ".yml");
    final YAMLKeyValue keyValue = ReadAction.computeBlocking(() -> {
      final int offset = myFixture.getCaretOffset();
      final PsiElement elementAtCaret = myFixture.getFile().findElementAt(offset);
      return PsiTreeUtil.getParentOfType(elementAtCaret, YAMLKeyValue.class, false);
    });
    assertNotNull(keyValue);

    final YAMLKeyValue dummyKV = ReadAction.computeBlocking(
      () -> YAMLElementGenerator.getInstance(myFixture.getProject()).createYamlKeyValue("foo", valueText));
    assertNotNull(ReadAction.computeBlocking(() -> dummyKV.getValue()));
    
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> keyValue.setValue(dummyKV.getValue()));

    PlatformTestUtil.assertSameLinesWithFile(getTestDataPath() + PlatformTestUtil.getTestName(testMethodName, true) + ".txt", ReadAction.computeBlocking(() -> myFixture.getFile().getText()), false);
  }

  private void doMappingTest(final String key, final String content) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(PlatformTestUtil.getTestName(testMethodName, true) + ".yml");

    final YAMLMapping mapping = ReadAction.computeBlocking(() -> {
      final int offset = myFixture.getCaretOffset();
      final PsiElement elementAtCaret = myFixture.getFile().findElementAt(offset);
      return PsiTreeUtil.getParentOfType(elementAtCaret, YAMLMapping.class, false);
    });
    
    if (mapping == null) {
      WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
        YAMLUtil.createI18nRecord((YAMLFile)myFixture.getFile(), new String[]{key}, content);
      });
    }
    else {
      assertNotNull(mapping);

      //final int indent = YAMLUtil.getIndentInThisLine(mapping);
      //final String indentString = StringUtil.repeatSymbol(' ', indent);

      final YAMLKeyValue dummyKeyValue = ReadAction.computeBlocking(
        () -> YAMLElementGenerator.getInstance(myFixture.getProject()).createYamlKeyValue(key, content));
      assertNotNull(dummyKeyValue);

      WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> mapping.putKeyValue(dummyKeyValue));
    }

    PlatformTestUtil.assertSameLinesWithFile(getTestDataPath() + PlatformTestUtil.getTestName(testMethodName, true) + ".txt", ReadAction.computeBlocking(() -> myFixture.getFile().getText()), false);
  }

  private void doDeleteTest() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(PlatformTestUtil.getTestName(testMethodName, true) + ".yml");

    final YAMLKeyValue keyValue = ReadAction.computeBlocking(() -> {
      final PsiElement element = myFixture.getElementAtCaret();
      return PsiTreeUtil.getParentOfType(element, YAMLKeyValue.class, false);
    });

    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> keyValue.getParentMapping().deleteKeyValue(keyValue));

    PlatformTestUtil.assertSameLinesWithFile(getTestDataPath() + PlatformTestUtil.getTestName(testMethodName, true) + ".txt", ReadAction.computeBlocking(() -> myFixture.getFile().getText()));
  }
}
