// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.shelf;

import com.intellij.ide.highlighter.ProjectFileType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ex.ProjectManagerEx;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vcs.VcsTestUtil;
import com.intellij.openapi.vcs.changes.shelf.ShelveChangesManager;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.OpenProjectTaskBuilder;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.util.text.DateFormatUtil;
import org.jdom.Element;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Calendar;
import java.util.Date;
import java.util.Objects;

import static com.intellij.openapi.vcs.Executor.debug;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class UnshelvedChangelistsCleaningTest {
  @TempDir
  Path tempDir;

  private Project myProject;
  private String myTestName;

  private Calendar myCalendar;
  private int TEST_YEAR;

  @BeforeEach
  void setUp(TestInfo testInfo) throws IOException {
    tempDir = tempDir.toRealPath();
    String methodName = testInfo.getTestMethod().orElseThrow().getName();
    myTestName = PlatformTestUtil.getTestName(methodName, true);
    // the test data expects a project that is not directory-based
    Path projectFile = tempDir.resolve(methodName + ProjectFileType.DOT_DEFAULT_EXTENSION);
    myProject = Objects.requireNonNull(
      ProjectManagerEx.getInstanceEx().openProject(projectFile, new OpenProjectTaskBuilder().projectName(methodName).build()));
    myCalendar = Calendar.getInstance();
    TEST_YEAR = 2000;
    myCalendar.set(TEST_YEAR, Calendar.JANUARY, 1);
  }

  @AfterEach
  void closeProject() {
    if (myProject != null && !myProject.isDisposed()) {
      PlatformTestUtil.forceCloseProjectWithoutSaving(myProject);
    }
  }

  @Test
  public void testDefaultCleaningWhenProjectOpened() throws Exception {
    myCalendar.add(Calendar.DAY_OF_MONTH, -7);
    doTest();
  }

  @Test
  public void testDefaultCleaningNothingToDelete() throws Exception {
    myCalendar.add(Calendar.DAY_OF_MONTH, -1);
    doTest();
  }

  @Test
  public void testCleaningWeek() throws Exception {
    myCalendar.add(Calendar.DAY_OF_MONTH, -7);
    doTest();
  }

  @Test
  public void testCleaningMonth() throws Exception {
    myCalendar.add(Calendar.MONTH, -1);
    doTest();
  }

  @Test
  public void testCleaningYear() throws Exception {
    myCalendar.add(Calendar.YEAR, -1);
    doTest();
  }

  private void doTest() throws Exception {
    String testDataPath = VcsTestUtil.getTestDataPath() + "/shelf/" + myTestName;
    File beforeFile = new File(testDataPath, "before");
    File afterFile = new File(testDataPath, "after");
    VirtualFile afterDir = StandardFileSystems.local().refreshAndFindFileByPath(afterFile.getAbsolutePath());
    assertNotNull(afterDir);
    File shelfFile = new File(myProject.getBasePath(), ".shelf");
    FileUtil.createDirectory(shelfFile);
    FileUtil.copyDir(beforeFile, shelfFile);
    VirtualFile shelfDir = StandardFileSystems.local().refreshAndFindFileByPath(shelfFile.getAbsolutePath());
    assertNotNull(shelfDir);
    File beforeXmlInfo = new File(testDataPath, "before.xml");
    assert (beforeXmlInfo.exists());
    Element element = JDOMUtil.load(beforeXmlInfo);
    ShelveChangesManager shelveChangesManager = ShelveChangesManager.getInstance(myProject);
    shelveChangesManager.loadState(element);
    shelfDir.refresh(false, true);

    assertFalse(shelveChangesManager.getRecycledShelvedChangeLists().isEmpty());
    Date calendarTime = myCalendar.getTime();
    String datePresentation = DateFormatUtil.formatDate(calendarTime);
    assertTrue(myCalendar.get(Calendar.YEAR) < TEST_YEAR, "Calendar date is: " + datePresentation);
    debug(datePresentation);
    shelveChangesManager.cleanUnshelved(myCalendar.getTimeInMillis());
    PlatformTestUtil.saveProject(myProject, true);
    shelfDir.refresh(false, true);
    afterDir.refresh(false, true);
    assertFalse(shelveChangesManager.getRecycledShelvedChangeLists().isEmpty());
    EdtTestUtil.runInEdtAndWait(() -> PlatformTestUtil.assertDirectoriesEqual(afterDir, shelfDir));
  }
}
