// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.vcs.changes.shelf;

import com.intellij.ide.highlighter.ProjectFileType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ex.ProjectManagerEx;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vcs.VcsTestUtil;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.OpenProjectTaskBuilder;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Objects;

import static com.intellij.openapi.vcs.changes.shelf.ShelveChangesManager.getInstance;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class ShelveChangesManagerMigrationTest {
  @TempDir
  Path tempDir;

  private Project myProject;
  private String myTestName;

  @BeforeEach
  void openProject(TestInfo testInfo) throws IOException {
    tempDir = tempDir.toRealPath();
    String methodName = testInfo.getTestMethod().orElseThrow().getName();
    myTestName = PlatformTestUtil.getTestName(methodName, true);
    // the test data expects a project that is not directory-based
    Path projectFile = tempDir.resolve(methodName + ProjectFileType.DOT_DEFAULT_EXTENSION);
    myProject = Objects.requireNonNull(
      ProjectManagerEx.getInstanceEx().openProject(projectFile, new OpenProjectTaskBuilder().projectName(methodName).build()));
  }

  @AfterEach
  void closeProject() {
    if (myProject != null && !myProject.isDisposed()) {
      PlatformTestUtil.forceCloseProjectWithoutSaving(myProject);
    }
  }

  @Test
  public void testMigrateInfo() throws Exception {
    doTest();
  }

  @Test
  public void testMigrateInfoRecycled() throws Exception {
    doTest();
  }

  @Test
  public void testMigrateInfoWithBinaries() throws Exception {
    doTest();
  }

  @Test
  public void testMigrateInfoWithVeryLongDescription() throws Exception {
    doTest();
  }

  @Test
  public void testMigrateWithResources() throws Exception {
    doTest(true);
  }

  private void doTest() throws Exception {
    doTest(false);
  }

  private void doTest(boolean migrateResources) throws Exception {
    String testDataPath = VcsTestUtil.getTestDataPath() + "/shelf/" + myTestName;
    File beforeFile = new File(testDataPath, "before");
    File afterFile = new File(testDataPath, "after");
    VirtualFile afterDir = StandardFileSystems.local().refreshAndFindFileByPath(afterFile.getAbsolutePath());
    File shelfFile = new File(myProject.getBasePath(), ".shelf");
    FileUtil.createDirectory(shelfFile);
    FileUtil.copyDir(beforeFile, shelfFile);
    VirtualFile shelfDir = StandardFileSystems.local().refreshAndFindFileByPath(shelfFile.getAbsolutePath());
    assertNotNull(shelfDir);
    File beforeXmlInfo = new File(testDataPath, "before.xml");
    assert (beforeXmlInfo.exists());
    Element element = JDOMUtil.load(beforeXmlInfo);
    ShelveChangesManager shelveChangesManager = getInstance(myProject);
    shelveChangesManager.loadState(element);
    if (migrateResources) {
      checkAndMigrateOldPatchResourcesToNewSchemeStorage(shelveChangesManager);
    }
    PlatformTestUtil.saveProject(myProject);
    shelfDir.refresh(false, true);
    EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.assertDirectoriesEqual(afterDir, shelfDir));
  }

  /**
   * Should be called only once: when Settings Repository plugin runs first time
   */
  private static void checkAndMigrateOldPatchResourcesToNewSchemeStorage(@NotNull ShelveChangesManager shelveChangesManager)
    throws IOException {
    for (ShelvedChangeList list : shelveChangesManager.getAllLists()) {
      Path newPatchDir = shelveChangesManager.getShelfResourcesDirectory().resolve(list.getName());
      ShelvedChangeList migrated = shelveChangesManager.createChangelistCopyWithChanges(list, newPatchDir);
      shelveChangesManager.saveListAsScheme(migrated);
      shelveChangesManager.clearShelvedLists(Collections.singletonList(list), false);
    }
  }
}
