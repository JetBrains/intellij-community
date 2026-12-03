// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.idea.devkit.testAssistant;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.projectRoots.ex.JavaSdkUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.PathUtil;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.idea.devkit.DevkitJavaTestsUtil;
import org.jetbrains.jps.model.java.JavaResourceRootType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.jetbrains.idea.devkit.testAssistant.TestDataPathFixtureKt.testDataPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestDataPath("$CONTENT_ROOT/testData/guessByExistingFiles")
@TestApplication
public class TestDataGuessByExistingFilesUtilTest {
  private final TestFixture<TestDataPathFixture> testData =
    testDataPathFixture(PathManager.getHomePath() + DevkitJavaTestsUtil.TESTDATA_PATH + "guessByExistingFiles",
                        false, moduleBuilder -> moduleBuilder.addLibrary("junit4", JavaSdkUtil.getJunit4JarPath()));

  private static final String RESOURCES_ROOT_NAME = "resources";

  @BeforeEach
  void setUp() throws IOException {
    JavaCodeInsightTestFixture myFixture = testData.get().getFixture();

    VirtualFile resourcesDir = WriteAction.computeAndWait(() -> testData.get().getContentRoot().createChildDirectory(this, RESOURCES_ROOT_NAME));
    PsiTestUtil.addSourceRoot(myFixture.getModule(), resourcesDir, JavaResourceRootType.RESOURCE);
  }


  @Test
  public void testGetTestName() {
    assertEquals("TestName", TestDataGuessByExistingFilesUtil.getTestName("testTestName"));
    // Kotlin backtick names, e.g. `fun `test alias-bound-unsound`()`
    assertEquals("alias-bound-unsound", TestDataGuessByExistingFilesUtil.getTestName("test alias-bound-unsound"));
    assertEquals("some name", TestDataGuessByExistingFilesUtil.getTestName("test some name "));
    assertEquals("", TestDataGuessByExistingFilesUtil.getTestName("test"));
  }

  @Test
  public void testMoreRelevantFiles() {
    PsiMethod testMethod = getTestMethod("TestMoreRelevant.java",
                                         "Test/testdata_file.txt", "TestMore/testdata_file.txt", "TestMoreRelevant/testdata_file.txt");
    PsiClass testClass = ReadAction.computeBlocking(() -> (PsiClass)testMethod.getParent());

    List<TestDataFile> result = ReadAction.computeBlocking(() -> TestDataGuessByExistingFilesUtil.suggestTestDataFiles("testdata_file", null, testClass));
    String resultPath = assertThat(result).singleElement().actual().getPath();
    assertTrue(resultPath.endsWith("TestMoreRelevant/testdata_file.txt"), resultPath);
  }

  @Test
  public void testCollectTestDataByExistingFilesBeforeAndAfter() {
    PsiMethod testMethod = getTestMethodWithBeforeAndAfterTestData();
    List<TestDataFile> result = TestDataGuessByExistingFilesUtil.collectTestDataByExistingFiles(testMethod, null);
    verifyResultForBeforeAndAfter(result);
  }

  @Test
  public void testSuggestTestDataFilesBeforeAndAfter() {
    PsiMethod testMethod = getTestMethodWithBeforeAndAfterTestData();
    List<TestDataFile> result = ReadAction.computeBlocking(() -> TestDataGuessByExistingFilesUtil.suggestTestDataFiles(
      TestDataGuessByExistingFilesUtil.getTestName(testMethod.getName()), null, testMethod.getContainingClass()));
    verifyResultForBeforeAndAfter(result);
  }

  @Test
  public void testCollectTestDataByExistingFilesBeforeAndSame() {
    PsiMethod testMethod = getTestMethodWithBeforeAndSameTestData();
    List<TestDataFile> result = TestDataGuessByExistingFilesUtil.collectTestDataByExistingFiles(testMethod, null);
    verifyResultForBeforeAndSame(result);
  }

  @Test
  public void testSuggestTestDataFilesBeforeAndSame() {
    PsiMethod testMethod = getTestMethodWithBeforeAndSameTestData();
    List<TestDataFile> result = ReadAction.computeBlocking(() -> TestDataGuessByExistingFilesUtil.suggestTestDataFiles(
      TestDataGuessByExistingFilesUtil.getTestName(testMethod.getName()), null, testMethod.getContainingClass()));
    verifyResultForBeforeAndSame(result);
  }

  @Test
  public void testCollectTestDataByExistingFilesAfterAndSame() {
    PsiMethod testMethod = getTestMethodWithAfterAndSameTestData();
    List<TestDataFile> result = TestDataGuessByExistingFilesUtil.collectTestDataByExistingFiles(testMethod, null);
    verifyResultForAfterAndSame(result);
  }

  @Test
  public void testSuggestTestDataFilesAfterAndSame() {
    PsiMethod testMethod = getTestMethodWithAfterAndSameTestData();
    List<TestDataFile> result = ReadAction.computeBlocking(() -> TestDataGuessByExistingFilesUtil.suggestTestDataFiles(
      TestDataGuessByExistingFilesUtil.getTestName(testMethod.getName()), null, testMethod.getContainingClass()));
    verifyResultForAfterAndSame(result);
  }

  @Test
  public void testCollectTestDataByExistingFilesOnlySame() {
    PsiMethod testMethod = getTestMethodWithOnlySameTestData();
    List<TestDataFile> result = TestDataGuessByExistingFilesUtil.collectTestDataByExistingFiles(testMethod, null);
    verifyResultForOnlySame(result);
  }

  @Test
  public void testSuggestTestDataFilesOnlySame() {
    PsiMethod testMethod = getTestMethodWithOnlySameTestData();
    List<TestDataFile> result = ReadAction.computeBlocking(() -> TestDataGuessByExistingFilesUtil.suggestTestDataFiles(
      TestDataGuessByExistingFilesUtil.getTestName(testMethod.getName()), null, testMethod.getContainingClass()));
    verifyResultForOnlySame(result);
  }

  @Test
  public void testCollectTestDataByDirName() {
    PsiMethod testMethod = getTestMethodWithTestDataDir();
    List<TestDataFile> result = ReadAction.computeBlocking(() -> TestDataGuessByExistingFilesUtil.suggestTestDataFiles(
      TestDataGuessByExistingFilesUtil.getTestName(testMethod.getName()), null, testMethod.getContainingClass()));
    assertEquals(2, result.size());
    assertTrue(result.get(0).exists() && result.get(1).exists());
    assertEquals(Set.of("before.java", "after.java"), ContainerUtil.map2Set(result, TestDataFile::getName));
  }

  @Test
  public void testGuessTestDataByRelatedByDirName() {
    PsiMethod testMethod = getTestMethodWithTestDataDirAndSibling();

    List<TestDataFile> result = ReadAction.computeBlocking(() -> TestDataGuessByExistingFilesUtil.guessTestDataName(testMethod));
    assertEquals(2, result.size());
    assertTrue(!result.get(0).exists() && !result.get(1).exists());
    assertEquals(Set.of("before.java", "after.java"), ContainerUtil.map2Set(result, TestDataFile::getName));
    String parentName1 = PathUtil.getFileName(PathUtil.getParentPath(result.get(0).getPath()));
    String parentName2 = PathUtil.getFileName(PathUtil.getParentPath(result.get(1).getPath()));

    String expected = ReadAction.computeBlocking(() -> StringUtil.decapitalize(TestDataGuessByExistingFilesUtil.getTestName(testMethod.getName())));
    assertEquals(expected, parentName1);
    assertEquals(expected, parentName2);
  }

  private PsiMethod getTestMethodWithBeforeAndAfterTestData() {
    return getTestMethod("SomeTest_BeforeAndAfter.java", "somethingBA_before.java", "somethingBA_after.java");
  }

  private PsiMethod getTestMethodWithBeforeAndSameTestData() {
    return getTestMethod("SomeTest_BeforeAndSame.java", "somethingBS_before.java", "somethingBS.java");
  }

  private PsiMethod getTestMethodWithAfterAndSameTestData() {
    return getTestMethod("SomeTest_AfterAndSame.java", "somethingAS_after.java", "somethingAS.java");
  }

  private PsiMethod getTestMethodWithTestDataDir() {
    return getTestMethod("SomeTestWithTestDataDir.java", "testDataForThisTest/before.java", "testDataForThisTest/after.java");
  }

  private PsiMethod getTestMethodWithTestDataDirAndSibling() {
    return getTestMethod("SomeTestWithTestDataDirAndSibling.java", "testDataForThisTest/before.java", "testDataForThisTest/after.java");
  }

  private PsiMethod getTestMethodWithOnlySameTestData() {
    return getTestMethod("SomeTest_OnlySame.java", "somethingS.java");
  }

  private PsiMethod getTestMethod(String classFileName, String... testDataFiles) {
    JavaCodeInsightTestFixture myFixture = testData.get().getFixture();
    myFixture.configureByFiles(classFileName);
    for (String file : testDataFiles) {
      myFixture.copyFileToProject(file, RESOURCES_ROOT_NAME + "/" + file);
    }

    PsiMethod testMethod = ReadAction.computeBlocking(() -> PsiTreeUtil.getParentOfType(myFixture.getElementAtCaret(), PsiMethod.class, false));
    assertNotNull(testMethod);
    return testMethod;
  }

  private static void verifyResultForBeforeAndAfter(List<TestDataFile> testDataFiles) {
    List<String> names = ContainerUtil.map(testDataFiles, TestDataFile::getName);
    assertNotNull(names);
    assertEquals(2, names.size(), names.toString());
    names = ContainerUtil.sorted(names);
    assertEquals("somethingBA_after.java", names.get(0));
    assertEquals("somethingBA_before.java", names.get(1));
  }

  private static void verifyResultForBeforeAndSame(List<TestDataFile> testDataFiles) {
    List<String> names = ContainerUtil.map(testDataFiles, TestDataFile::getName);
    assertNotNull(names);
    assertEquals(2, names.size(), names.toString());
    names = ContainerUtil.sorted(names);
    assertEquals("somethingBS.java", names.get(0));
    assertEquals("somethingBS_before.java", names.get(1));
  }

  private static void verifyResultForAfterAndSame(List<TestDataFile> testDataFiles) {
    List<String> names = ContainerUtil.map(testDataFiles, TestDataFile::getName);
    assertNotNull(names);
    assertEquals(2, names.size(), names.toString());
    names = ContainerUtil.sorted(names);
    assertEquals("somethingAS.java", names.get(0));
    assertEquals("somethingAS_after.java", names.get(1));
  }

  private static void verifyResultForOnlySame(List<TestDataFile> testDataFiles) {
    List<String> names = ContainerUtil.map(testDataFiles, TestDataFile::getName);
    assertNotNull(names);
    assertEquals(1, names.size());
    assertEquals("somethingS.java", names.get(0));
  }
}
