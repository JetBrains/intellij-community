// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.lang.ant;

import com.intellij.codeInsight.completion.CodeCompletionHandlerBase;
import com.intellij.codeInsight.completion.CompletionType;
import com.intellij.codeInsight.lookup.Lookup;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.LookupManager;
import com.intellij.codeInsight.lookup.impl.LookupManagerImpl;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestDataFile;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.util.List;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class AntCompletionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String myTestMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    myTestMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(PluginPathManager.getPluginHomePath("ant") + "/tests/data/psi/completion/");
  }

  private String getTestName(boolean lowercaseFirstLetter) {
    return PlatformTestUtil.getTestName(myTestMethodName, lowercaseFirstLetter);
  }

  private void configureByFile(@NotNull @TestDataFile @NonNls String relativePath) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(relativePath);
    VirtualFile file = myFixture.getFile().getVirtualFile();
    EdtTestUtil.runInEdtAndWait(() -> AntSupport.markFileAsAntFile(file, myFixture.getProject(), true));
  }

  private void checkResultByFile(@NotNull String expectedFilePath) {
    codeInsightFixture.get().checkResultByFile(expectedFilePath);
  }

  @Test
  public void testSimpleProperty() {
    configureByFile("test1.xml");
    performNormalCompletion();
    assertNotNull(getItems());
    assertTrue(getItems().length > 0);
    select();
  }

  @Test
  public void testSimplePropertyWithDot1() {
    configureByFile("test2.xml");
    performNormalCompletion();
    assertNotNull(getItems());
    assertTrue(getItems().length > 0);
    select();
  }

  @Test
  public void testSimplePropertyWithDot2() {
    configureByFile("test4.xml");
    performNormalCompletion();
    assertNotNull(getItems());
    assertTrue(getItems().length > 0);
    select();
  }

  @Test
  public void testSimplePropertyWithDot3() {
    configureByFile("/test5.xml");
    performNormalCompletion();
    assertNotNull(getItems());
    assertTrue(getItems().length > 0);
    select();
  }

  @Test
  public void testReplace1() {
    configureByFile("test10.xml");
    performNormalCompletion();
    assertNotNull(getItems());
    select(Lookup.REPLACE_SELECT_CHAR, getSelected());
    checkResultByFile("test10-out.xml");
  }

  @Test
  public void testSimplePropertyWithDot4() {
    configureByFile("/test6.xml");
    performNormalCompletion();
    assertNotNull(getItems());
    assertTrue(getItems().length > 0);
    select();
  }

  @Test
  public void testSimplePropertyWithDotAndMulityReference() {
    configureByFile("test7.xml");
    performNormalCompletion();
    final LookupElement[] items = getItems();
    assertNotNull(items);
    assertTrue(items.length > 0);
    select();
  }

  @Test
  public void testSimplePropertyWithNoPrefix() {
    configureByFile("test3.xml");
    performNormalCompletion();
    assertNotNull(getItems());
    assertTrue(getItems().length > 0);
    select();
  }

  @Test
  public void testInsertion1() {
    configureByFile("test8.xml");
    performNormalCompletion();

    checkResultByFile("/test8-out.xml");
  }

  @Test
  public void testInsertion2() {
    configureByFile("test9.xml");
    performNormalCompletion();
    checkResultByFile("/test8-out.xml");
  }

  @Test
  public void testTargetCompletion() {
    configureByFile("targetCompletion.xml");
    performNormalCompletion();
    checkResultByFile("/targetCompletion-out.xml");
  }

  @Test
  public void testTargetCompletion2() {
    final String filePath = "targetCompletion2.xml";

    configureByFile(filePath);

    performNormalCompletion();
    //select();
    checkResultByFile("/targetCompletion2-out.xml");
  }

  @Test
  public void testEntityCompletion() {
    configureByFile("EntityCompletion.xml");
    performNormalCompletion();

    checkResultByFile("EntityCompletion-out.xml");
  }

  @Test
  public void testRestrictedTagCompletion() {
    configureByFile("RestrictedTagCompletion.xml");
    performNormalCompletion();
    assertNotNull(getItems());
    assertTrue(getItems().length > 0);
    select();
    checkResultByFile("RestrictedTagCompletion-out.xml");
  }

  @Test
  public void testTargetAttributesCompletion() {
    final String testName = getTestName(false);
    configureByFile(testName + ".xml");
    performNormalCompletion();

    final LookupElement[] lookupItems = getItems();
    assertNotNull(lookupItems, "Target attributes should be present");
    assertTrue(lookupItems.length > 0);

    checkResultByFile(testName + "-out.xml");
  }

  @Test
  public void testEndTagCompletion() {
    doTest();
  }

  @Test
  public void testTargetIfAttrEasterEgg() {
    doTest();
  }

  @Test
  public void testTargetUnlessAttrEasterEgg() {
    doTest();
  }

  // TODO implement refs to params
  public void _testMacrodefParam() {
    doTest();
  }

  // TODO implement refs to params
  public void _testMacrodefParam1() {
    doTest();
  }

  @Test
  public void testMacrodefNestedElement() {
    doTest();
  }

  private void doTest() {
    final String testName = getTestName(false);
    configureByFile(testName + ".xml");
    performNormalCompletion();
    checkResultByFile(testName + "-out.xml");
  }

  private void select() {
    select(Lookup.NORMAL_SELECT_CHAR, getSelected());
  }

  private void performNormalCompletion() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(
      () -> new CodeCompletionHandlerBase(CompletionType.BASIC).invokeCompletion(myFixture.getProject(), myFixture.getEditor()));
  }

  private void select(char completionChar, LookupElement item) {
    Project project = codeInsightFixture.get().getProject();
    EdtTestUtil.runInEdtAndWait(() -> ((LookupManagerImpl)LookupManager.getInstance(project)).forceSelection(completionChar, item));
  }

  private LookupElement getSelected() {
    final Lookup lookup = LookupManager.getInstance(codeInsightFixture.get().getProject()).getActiveLookup();
    return lookup.getCurrentItem();
  }

  private LookupElement @NotNull [] getItems() {
    final List<LookupElement> list = LookupManager.getInstance(codeInsightFixture.get().getProject()).getActiveLookup().getItems();
    return list.toArray(LookupElement.EMPTY_ARRAY);
  }


}
