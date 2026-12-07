// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.sh.rename;

import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.sh.ShTestData;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

@TestApplication
public class ShFunctionRenamingTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String myTestName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    myTestName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true);
    codeInsightFixture.get().setTestDataPath(ShTestData.getTestDataPath() + "/rename/");
  }

  @Test
  public void testFunctionCaseOne() {
    doTest("echo");
  }

  @Test
  public void testFunctionCaseTwo() {
    doTest("foo");
  }

  @Test
  public void testFunctionIDEA263122() {
    doTest("addVersion");
  }

  @Test
  public void testOverridingFunction() {
    doTest("bar");
  }

  @Test
  public void testFunctionMultipleCases() {
    doTest("exit");
  }

  @Test
  public void testImportedFunctionRename() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addFileToProject("source.sh", """
      #!/bin/zsh
      source ./target.sh
      foo""");
    PsiFile target = myFixture.addFileToProject("target.sh", """
      #!/bin/zsh
      function <caret>foo() {
          echo "Simple text"
      }""");
    myFixture.configureFromExistingVirtualFile(target.getVirtualFile());
    EdtTestUtil.runInEdtAndWait(() -> myFixture.renameElementAtCaret("bar"));
    myFixture.checkResult("source.sh", """
      #!/bin/zsh
      source ./target.sh
      bar""", false);
    myFixture.checkResult("""
                            #!/bin/zsh
                            function <caret>bar() {
                                echo "Simple text"
                            }""");
  }

  private void doTest(@Nullable String newName) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(myTestName + ".before.sh");
    EdtTestUtil.runInEdtAndWait(() -> myFixture.renameElementAtCaret(newName));
    myFixture.checkResultByFile(myTestName + ".after.sh");
  }
}
