// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.yaml.resolve;

import com.intellij.openapi.application.ex.PathManagerEx;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.refactoring.BaseRefactoringProcessor;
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
import java.io.IOException;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class YAMLRenameTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  private String getTestDataPath() {
    return PathManagerEx.getCommunityHomePath() + "/plugins/yaml/backend/testData/org/jetbrains/yaml/resolve/data/";
  }

  @Test
  public void testAnchorsAndAliases() {
    doSuccessfulTest("zzz");
  }

  @Test
  public void testPossibleRename1() {
    doSuccessfulTest("zzz");
  }

  @Test
  public void testPossibleRename2() {
    doSuccessfulTest("zzz");
  }

  @Test
  public void testConflictPostTest() {
    doConflictTest("post");
  }

  @Test
  public void testConflictPrevTest() {
    doConflictTest("prev");
  }

  private void doSuccessfulTest(@NotNull String newName) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String testName = PlatformTestUtil.getTestName(testMethodName, true);
    myFixture.configureByFile(testName + ".yml");
    EdtTestUtil.runInEdtAndWait(() -> myFixture.testRename(testName + ".rename.txt", newName));
  }

  private void doConflictTest(@NotNull String newName) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String testName = PlatformTestUtil.getTestName(testMethodName, true);
    String answerFilePath = getTestDataPath() + testName + ".conflicts.txt";
    myFixture.configureByFile(testName + ".yml");
    try {
      EdtTestUtil.runInEdtAndWait(() -> myFixture.renameElementAtCaret(newName));
      fail("Expected conflicts: \n" + FileUtil.loadFile(new File(answerFilePath)));
    }
    catch (BaseRefactoringProcessor.ConflictsInTestsException e) {
      // exception expected
      PlatformTestUtil.assertSameLinesWithFile(answerFilePath, e.getMessage());
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }
}
