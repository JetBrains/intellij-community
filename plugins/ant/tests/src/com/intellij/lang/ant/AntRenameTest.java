/*
 * Copyright 2000-2009 JetBrains s.r.o.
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
package com.intellij.lang.ant;

import com.intellij.codeInsight.TargetElementUtil;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiNamedElement;
import com.intellij.refactoring.RefactoringFactory;
import com.intellij.refactoring.RenameRefactoring;
import com.intellij.testFramework.EdtTestUtil;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class AntRenameTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String myTestMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    myTestMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  @Test
  public void testSimpleProperty() {
    doTest();
  }

  @Test
  public void testSimplePropertyReference() {
    doTest();
  }

  @Test
  public void testParam() {
    doTest();
  }

  @Test
  public void testParamReference() {
    doTest();
  }

  @Test
  public void testRefid() {
    doTest();
  }

  @Test
  public void testRefidReference() {
    doTest();
  }

  @Test
  public void testRefidReferenceInDependieTarget() {
    doTest();
  }

  @Test
  public void testSingleTarget() {
    doTest();
  }

  @Test
  public void testSingleTargetReference() {
    doTest();
  }

  @Test
  public void testAntCall() {
    doTest();
  }

  @Test
  public void testAntCallReference() {
    doTest();
  }

  @Test
  public void testDependsTarget1() {
    doTest();
  }

  @Test
  public void testDependsTarget2() {
    doTest();
  }

  @Test
  public void testDependsTargetReference1() {
    doTest();
  }

  @Test
  public void testDependsTargetReference2() {
    doTest();
  }

  @Test
  public void testTargetProperties() {
    doTest();
  }

  @Test
  public void testTstampProperty() {
    doTest();
  }

  @Test
  public void testTstampProperty1() {
    doTest();
  }

  /*
  [jeka: behaviour changed - no property definitions in target's if/unless attributes anymore]
  
  public void testTargetIfProperty() throws Exception {
    doTest();
  }

  public void testTargetUnlessProperty() throws Exception {
    doTest();
  }
  */

  @Test
  public void testInputProperty() {
    doTest();
  }

  @Test
  public void testInputProperty1() {
    doTest();
  }

  @Test
  public void testRenameByRef() {
    doTest();
  }

  @Test
  public void testRenameByDeclaration() {
    doTest();
  }

  private static @NotNull String getTestDataPath() {
    return PluginPathManager.getPluginHomePath("ant").replace('\\', '/') + "/tests/data/psi/rename/";
  }

  private void doTest() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String filename = PlatformTestUtil.getTestName(myTestMethodName, true) + ".xml";
    VirtualFile vfile = VirtualFileManager.getInstance().findFileByUrl("file://" + getTestDataPath() + filename);
    String text = ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(vfile).getText());
    final int off = text.indexOf("<ren>");
    text = text.replace("<ren>", "");
    myFixture.configureByText(filename, text);
    assertNotNull(myFixture.getFile());
    PsiElement element = ReadAction.computeBlocking(() -> TargetElementUtil.getInstance().findTargetElement(
      myFixture.getEditor(),
      TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED | TargetElementUtil.ELEMENT_NAME_ACCEPTED,
      off));
    assertNotNull(element);
    assertTrue(element instanceof PsiNamedElement);
    final RenameRefactoring rename = ReadAction.computeBlocking(
      () -> RefactoringFactory.getInstance(myFixture.getProject()).createRename(element, ((PsiNamedElement)element).getName() + "-after"));
    rename.setSearchInComments(false);
    rename.setSearchInNonJavaFiles(false);
    EdtTestUtil.runInEdtAndWait(() -> rename.run());
    myFixture.checkResultByFile(filename + "-after");
  }
}
