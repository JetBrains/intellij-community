/*
 * Copyright 2000-2015 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.intellij.codeInsight.completion;

import com.intellij.codeInsight.CodeInsightSettings;
import com.intellij.codeInsight.lookup.Lookup;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.LookupEvent;
import com.intellij.codeInsight.lookup.LookupManager;
import com.intellij.codeInsight.lookup.impl.LookupImpl;
import com.intellij.codeInsight.lookup.impl.LookupManagerImpl;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.io.File;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

@SuppressWarnings({"ALL"})
@TestApplication
public class XmlSmartEnterTest {
  private static final String BASE_PATH = "/smartEnter";

  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;
  private LookupElement[] myItems;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  @Test
  public void testSmartFinish1() throws Throwable {
    doCompletionPopupTest(PlatformTestUtil.getTestName(testMethodName, false));
  }

  @Test
  public void testSmartFinish2() throws Throwable {
    boolean old = CodeInsightSettings.getInstance().AUTOCOMPLETE_ON_CODE_COMPLETION;
    CodeInsightSettings.getInstance().AUTOCOMPLETE_ON_CODE_COMPLETION = false;
    try {
      doCompletionPopupTest(PlatformTestUtil.getTestName(testMethodName, false));
    }
    finally {
      CodeInsightSettings.getInstance().AUTOCOMPLETE_ON_CODE_COMPLETION = old;
    }
  }

  @Test
  public void testSmartFinish3() throws Exception {
    doSmartEnterTest("SmartFinish1");
  }

  @Test
  public void testSmartFinish4() throws Exception {
    doSmartEnterTest("SmartFinish2");
  }

  @Test
  public void testSmartFinish5() throws Exception {
    doSmartEnterTest("SmartFinish3");
  }

  @Test
  public void testSmartFinish_IDEADEV_29628() throws Exception {
    doSmartEnterTest("IDEADEV_29628");
  }

  @Test
  public void testSmartFinishWithWrongAttribute() throws Exception {
    doSmartEnterTest("WrongAttribute");
  }

  @Test
  public void testOpenAttribute() throws Exception {
    doSmartEnterTest("OpenAttribute");
  }

  @Test
  public void testComplete1() throws Exception {
    _doTest("Tag.xml", "Tag_after.xml");
  }

  private void doCompletionPopupTest(String baseName) throws Exception {
    _doTestCompletion(baseName + ".xml", baseName + "_after.xml");
  }

  @Test
  public void testSmartCloseTag() throws Exception {
    codeInsightFixture.get().configureByFile(BASE_PATH + "/" + "CompleteMissingTag.xml");
    performSmartEnterAction();
    codeInsightFixture.get().checkResultByFile(BASE_PATH + "/" + "CompleteMissingTag_after_1.xml", true);
    performSmartEnterAction();
    codeInsightFixture.get().checkResultByFile(BASE_PATH + "/" + "CompleteMissingTag_after_2.xml", true);
    performSmartEnterAction();
    codeInsightFixture.get().checkResultByFile(BASE_PATH + "/" + "CompleteMissingTag_after_3.xml", true);
    performSmartEnterAction();
    codeInsightFixture.get().checkResultByFile(BASE_PATH + "/" + "CompleteMissingTag_after_4.xml", true);
    performSmartEnterAction();
    codeInsightFixture.get().checkResultByFile(BASE_PATH + "/" + "CompleteMissingTag_after_5.xml", true);
  }

  @Test
  public void testSmartCloseTag2() throws Exception {
    _doTest("idea103417_1.xml", "idea103417_1_after.xml");
    _doTest("idea103417_2.xml", "idea103417_2_after.xml");
  }

  @Test
  public void testEmptyHtml() throws Exception {
    _doTestCompletion("EmptyHtml.html", "EmptyHtml_after.html");
    _doTestCompletion("EmptyHtml2.html", "EmptyHtml2_after.html");
  }

  private void _doTestCompletion(final String name, final String after_name) throws Exception {
    codeInsightFixture.get().configureByFile(BASE_PATH + "/" + name);
    EdtTestUtil.runInEdtAndWait(() -> {
      performCompletionAction();
      select(Lookup.COMPLETE_STATEMENT_SELECT_CHAR);
    });
    codeInsightFixture.get().checkResultByFile(BASE_PATH + "/" + after_name);
  }

  private void doSmartEnterTest(String baseName) throws Exception {
    _doTest(baseName + ".xml", baseName + "_after.xml");
  }

  private void _doTest(String filename, String filename_after) throws Exception {
    codeInsightFixture.get().configureByFile(BASE_PATH + "/" + filename);
    performSmartEnterAction();
    codeInsightFixture.get().checkResultByFile(BASE_PATH + "/" + filename_after, true);
  }

  private void performSmartEnterAction() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    WriteCommandAction.writeCommandAction(myFixture.getProject()).run(() -> {
      new XmlSmartEnterProcessor().process(myFixture.getProject(), myFixture.getEditor(), myFixture.getFile());
    });
  }

  private void performCompletionAction() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    new CodeCompletionHandlerBase(CompletionType.BASIC).invokeCompletion(myFixture.getProject(), myFixture.getEditor());
    final LookupImpl lookup = (LookupImpl)LookupManager.getActiveLookup(myFixture.getEditor());
    myItems = lookup == null ? null : lookup.getItems().toArray(LookupElement.EMPTY_ARRAY);
  }

  private void select(final char c) {
    if (!LookupEvent.isSpecialCompletionChar(c)) {
      codeInsightFixture.get().type(c);
      return;
    }

    final LookupManagerImpl manager = (LookupManagerImpl) LookupManager.getInstance(codeInsightFixture.get().getProject());
    final Lookup lookup = manager.getActiveLookup();
    if(lookup != null) {
      manager.forceSelection(c, lookup.getCurrentItem());
    }
  }

  private static @NotNull String getTestDataPath() {
    return PlatformTestUtil.getCommunityPath().replace(File.separatorChar, '/') + "/xml/tests/testData/";
  }
}
