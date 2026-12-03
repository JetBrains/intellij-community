// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.idea.devkit.testAssistant;

import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFileSystemItem;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiReference;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.idea.devkit.DevkitJavaTestsUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.BeforeEach;

import static org.jetbrains.idea.devkit.testAssistant.TestDataPathFixtureKt.testDataPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestDataPath("$CONTENT_ROOT/testData/resolveTestDataPath/")
@TestApplication
public class TestDataPathResolvingTest {
  private final TestFixture<TestDataPathFixture> testData =
    testDataPathFixture(PathManager.getHomePath() + DevkitJavaTestsUtil.TESTDATA_PATH + "resolveTestDataPath");

  private String testName;

  @BeforeEach
  void setUpTestName(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), false);
  }

  @Test
  public void testProjectRootReference() {
    JavaCodeInsightTestFixture myFixture = testData.get().getFixture();
    VirtualFile projectBaseDir = PlatformTestUtil.getOrCreateProjectBaseDir(myFixture.getProject());
    doTest(ReadAction.computeBlocking(() -> PsiManager.getInstance(myFixture.getProject()).findDirectory(projectBaseDir)));
  }

  @Test
  public void testReferencesAfterProjectRoot() {
    JavaCodeInsightTestFixture myFixture = testData.get().getFixture();
    doTest(ReadAction.computeBlocking(() -> PsiManager.getInstance(myFixture.getProject()).findDirectory(testData.get().getProjectSubdir())));
  }

  @Test
  public void testContentRootReference() {
    JavaCodeInsightTestFixture myFixture = testData.get().getFixture();
    doTest(ReadAction.computeBlocking(() -> PsiManager.getInstance(myFixture.getProject()).findDirectory(testData.get().getContentRoot())));
  }

  @Test
  public void testReferencesAfterContentRoot() {
    JavaCodeInsightTestFixture myFixture = testData.get().getFixture();
    doTest(ReadAction.computeBlocking(() -> PsiManager.getInstance(myFixture.getProject()).findDirectory(testData.get().getContentRootSubdir())));
  }

  private void doTest(@Nullable PsiFileSystemItem expectedResolve) {
    JavaCodeInsightTestFixture myFixture = testData.get().getFixture();
    myFixture.configureByFile(testName + ".java");
    ReadAction.runBlocking(() -> {
      final PsiReference referenceAt = myFixture.getFile().findReferenceAt(myFixture.getEditor().getCaretModel().getOffset());
      assertNotNull(referenceAt);
      assertEquals(expectedResolve, referenceAt.resolve());
    });
  }

}
