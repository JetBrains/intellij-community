// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.grazie.spellchecker.dictionary;

import com.intellij.grazie.spellchecker.inspection.SpellcheckerInspectionTestFixture;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.spellchecker.SpellCheckerManager;
import com.intellij.spellchecker.settings.SpellCheckerSettings;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.PathUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

import static com.intellij.grazie.spellchecker.inspection.SpellcheckerInspectionTestFixtureKt.spellcheckerInspectionFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static com.intellij.spellchecker.SpellCheckerManagerKt.isDic;

@TestApplication
public class CustomDictionaryTest {
  private static final String TEST_DIC = "test.dic";
  private static final String NEW_TEST_DIC = "new_" + TEST_DIC;
  private static final String TEST_TXT = "test.txt";
  private static final String TEST_EXTENSIONLESS = "test";
  private static final String TEST_DIC_AFTER = TEST_DIC + ".after";
  public static final String TEMP = "temp";
  private SpellCheckerSettings settings;
  private SpellCheckerManager spellCheckerManager;
  private VirtualFile dictDir;

  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<SpellcheckerInspectionTestFixture> spellchecker = spellcheckerInspectionFixture(
    projectFixture, Paths.get(SpellcheckerInspectionTestFixture.SPELLCHECKER_TEST_DATA_PATH, "inspection", "dictionary").toString()
  );

  @BeforeEach
  void setUp() throws Exception {
    settings = SpellCheckerSettings.getInstance(spellchecker.get().getProject());
    spellCheckerManager = SpellCheckerManager.getInstance(spellchecker.get().getProject());

    List<String> oldPaths = settings.getCustomDictionariesPaths();
    WriteAction.runAndWait(() -> {
      dictDir = VfsUtil.createDirectoryIfMissing(spellchecker.get().getProject().getBasePath() + "/" + getDictDirName());
      VirtualFile testDataDir = spellchecker.get().getFixture().copyDirectoryToProject(spellchecker.get().getTestName(true), getDictDirName());
      VfsUtil.copyDirectory(this, testDataDir, dictDir, null);
    });

    List<String> testDictionaries = new ArrayList<>();
    VfsUtilCore.processFilesRecursively(dictDir, file -> {
      if (isDic(file.getName()) && !isTestTxtFile(file)) {
        testDictionaries.add(PathUtil.toSystemDependentName(file.getPath()));
      }
      return true;
    });
    settings.setCustomDictionariesPaths(testDictionaries);
    Disposer.register(spellchecker.get().getTestRootDisposable(), () -> settings.setCustomDictionariesPaths(oldPaths));
    spellCheckerManager.fullConfigurationReload();
  }

  @NotNull
  private String getDictDirName() {
    return spellchecker.get().getTestName(true) + "_dict";
  }

  @AfterEach
  void tearDown() throws Exception {
    if (dictDir != null && dictDir.exists()) {
      WriteAction.runAndWait(() -> dictDir.delete(this));
    }
  }

  private static boolean isTestTxtFile(VirtualFile file) {
    return file.getName().equals("test.after.txt") || file.getName().equals("test.before.txt");
  }

  private VirtualFile getTestDictionaryFile() {
    return dictDir.findChild(TEST_DIC);
  }

  private VirtualFile getTestDictionaryAfter() {
    return dictDir.findChild(TEST_DIC_AFTER);
  }

  private void modifyDictContent(String dictName, String newContent) throws IOException {
    WriteAction.runAndWait(() -> VfsUtil.saveText(dictDir.findChild(dictName), newContent));
  }

  private void doBeforeCheck() {
    spellchecker.get().doTest(Paths.get(spellchecker.get().getTestName(true), "test.before.txt").toString());
  }

  private void doAfterCheck() {
    spellchecker.get().doTest(Paths.get(spellchecker.get().getTestName(true), "test.after.txt").toString());
  }

  private void doDictTest() throws IOException {
    doDictTest(TEST_DIC);
  }

  private void doDictTest(String dictName) throws IOException {
    doBeforeCheck();
    modifyDictContent(dictName, VfsUtilCore.loadText(getTestDictionaryAfter()));
    doAfterCheck();
  }

  private void doNewDictTest() throws IOException {
    doBeforeCheck();
    WriteAction.runAndWait(() -> getTestDictionaryAfter().copy(this, getTestDictionaryAfter().getParent(), NEW_TEST_DIC));
    doAfterCheck();
  }

  private void doLoadTest() throws IOException {
    final VirtualFile file = getTestDictionaryAfter();
    final String new_test_dic = FileUtil.toSystemIndependentName(file.getParent().getPath() + File.separator + NEW_TEST_DIC);
    settings.getCustomDictionariesPaths().add(new_test_dic);
    spellCheckerManager.fullConfigurationReload();
    try {
      doBeforeCheck();
      WriteAction.runAndWait(() -> file.copy(this, file.getParent(), NEW_TEST_DIC));
      doAfterCheck();
    }
    finally {
      //back to initial state
      WriteAction.runAndWait(() -> file.getParent().findChild(NEW_TEST_DIC).delete(this));
      settings.getCustomDictionariesPaths().remove(new_test_dic);
      spellCheckerManager.fullConfigurationReload();
    }
  }

  private void doRemoveDictTest() throws IOException {
    doBeforeCheck();
    WriteAction.runAndWait(() -> getTestDictionaryFile().delete(this));
    doAfterCheck();
  }

  @Test
  public void testAddDictionary() throws IOException {
    doNewDictTest();
  }

  @Test
  public void testAddOneMoreDictionary() throws IOException {
    doNewDictTest();
  }

  @Test
  public void testRemoveDictionary() throws IOException {
    doRemoveDictTest();
  }

  @Test
  public void testRemoveOneOfDictionaries() throws IOException {
    doRemoveDictTest();
  }

  @Test
  public void testAddToCustomDic() throws IOException {
    doDictTest();
  }

  @Test
  public void testAddTxtToCustomDic() throws IOException {
    doDictTest(TEST_TXT);
  }

  @Test
  public void testAddExtensionlessToCustomDic() throws IOException {
    doDictTest(TEST_EXTENSIONLESS);
  }

  @Test
  public void testAddAnotherToCustomDic() throws IOException {
    doDictTest();
  }

  @Test
  public void testRemoveFromCustomDic() throws IOException {
    doDictTest();
  }

  @Test
  public void testAddSeveralWords() throws IOException {
    doDictTest();
  }

  @Test
  public void testModifyDict() throws IOException {
    doDictTest();
  }

  @Test
  public void testUtf8Dict() throws IOException {
    doLoadTest();
  }

  @Test
  public void testUtf16BEDict() throws IOException {
    doLoadTest();
  }

  @Test
  public void testUtf16DictFirstWordToCheck() throws IOException {
    doLoadTest();
  }

  @Test
  public void testUtf16LEDict() throws IOException {
    doLoadTest();
  }

  @Test
  public void testMoveDict() throws IOException {
    try {
      doBeforeCheck();
      WriteAction.runAndWait(() -> getTestDictionaryFile().move(this, PlatformTestUtil.getOrCreateProjectBaseDir(spellchecker.get().getProject())));
      doAfterCheck();
    }
    finally {
      WriteAction.runAndWait(() -> {
        final VirtualFile child = PlatformTestUtil.getOrCreateProjectBaseDir(spellchecker.get().getProject()).findChild(TEST_DIC);
        if (child.exists()) {
          child.delete(this);
        }
      });
    }
  }

  @Test
  public void testRenameToDict() throws IOException {
    doBeforeCheck();
    WriteAction.runAndWait(() -> getTestDictionaryAfter().rename(this, TEST_DIC));
    doAfterCheck();
  }

  @Test
  public void testRenameToTxt() throws IOException {
    doBeforeCheck();
    WriteAction.runAndWait(() -> getTestDictionaryFile().rename(this, "test.txt"));
    doAfterCheck();
  }

  @Test
  public void testRenameToExtensionless() throws IOException {
    doBeforeCheck();
    WriteAction.runAndWait(() -> getTestDictionaryFile().rename(this, "test"));
    doAfterCheck();
  }

  @Test
  public void testRenameStillDicExtension() throws IOException {
    doBeforeCheck();
    WriteAction.runAndWait(() -> getTestDictionaryFile().rename(this, "still.dic"));
    doAfterCheck();
  }

  @Test
  public void testRenameStillNotDicExtension() throws IOException {
    doBeforeCheck();
    WriteAction.runAndWait(() -> getTestDictionaryAfter().rename(this, "still_not_dic.extension"));
    doAfterCheck();
  }


  @Test
  public void testRemoveDictDir() throws IOException {
    doBeforeCheck();
    WriteAction.runAndWait(() -> dictDir.delete(this));
    doAfterCheck();
  }

  @Test
  public void testMoveDictDir() throws IOException {
    try {
      doBeforeCheck();
      WriteAction.runAndWait(
        () -> dictDir.move(this, PlatformTestUtil.getOrCreateProjectBaseDir(spellchecker.get().getProject()).createChildDirectory(this, "new_dir"))
      );
      doAfterCheck();
    }
    finally {
      WriteAction.runAndWait(() -> {
        final VirtualFile dir = PlatformTestUtil.getOrCreateProjectBaseDir(spellchecker.get().getProject()).findChild("new_dir");
        if (dir.exists()) {
          dir.delete(this);
        }
      });
    }
  }
}
