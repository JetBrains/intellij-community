// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.shelf

import com.intellij.ide.highlighter.ProjectFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vcs.Executor.debug
import com.intellij.openapi.vcs.VcsTestUtil
import com.intellij.openapi.vcs.changes.shelf.ShelveChangesManager
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.testFramework.OpenProjectTaskBuilder
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.text.DateFormatUtil
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.util.Calendar

@TestApplication
class UnshelvedChangelistsCleaningTest {
  @TempDir
  lateinit var tempDir: Path

  private lateinit var project: Project
  private lateinit var testName: String

  private lateinit var calendar: Calendar
  private var TEST_YEAR = 0

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    tempDir = tempDir.toRealPath()
    val methodName = testInfo.testMethod.orElseThrow().name
    testName = PlatformTestUtil.getTestName(methodName, true)
    // the test data expects a project that is not directory-based
    val projectFile = tempDir.resolve(methodName + ProjectFileType.DOT_DEFAULT_EXTENSION)
    project = ProjectManagerEx.getInstanceEx().openProject(projectFile, OpenProjectTaskBuilder().projectName(methodName).build())!!
    calendar = Calendar.getInstance()
    TEST_YEAR = 2000
    calendar.set(TEST_YEAR, Calendar.JANUARY, 1)
  }

  @AfterEach
  fun closeProject() {
    if (::project.isInitialized && !project.isDisposed) {
      PlatformTestUtil.forceCloseProjectWithoutSaving(project)
    }
  }

  @Test
  fun testDefaultCleaningWhenProjectOpened() {
    calendar.add(Calendar.DAY_OF_MONTH, -7)
    doTest()
  }

  @Test
  fun testDefaultCleaningNothingToDelete() {
    calendar.add(Calendar.DAY_OF_MONTH, -1)
    doTest()
  }

  @Test
  fun testCleaningWeek() {
    calendar.add(Calendar.DAY_OF_MONTH, -7)
    doTest()
  }

  @Test
  fun testCleaningMonth() {
    calendar.add(Calendar.MONTH, -1)
    doTest()
  }

  @Test
  fun testCleaningYear() {
    calendar.add(Calendar.YEAR, -1)
    doTest()
  }

  private fun doTest() {
    val testDataPath = VcsTestUtil.getTestDataPath() + "/shelf/" + testName
    val beforeFile = File(testDataPath, "before")
    val afterFile = File(testDataPath, "after")
    val afterDir = StandardFileSystems.local().refreshAndFindFileByPath(afterFile.absolutePath)
    assertNotNull(afterDir)
    val shelfFile = File(project.basePath, ".shelf")
    FileUtil.createDirectory(shelfFile)
    FileUtil.copyDir(beforeFile, shelfFile)
    val shelfDir = StandardFileSystems.local().refreshAndFindFileByPath(shelfFile.absolutePath)
    assertNotNull(shelfDir)
    val beforeXmlInfo = File(testDataPath, "before.xml")
    assert(beforeXmlInfo.exists())
    val element = JDOMUtil.load(beforeXmlInfo)
    val shelveChangesManager = ShelveChangesManager.getInstance(project)
    timeoutRunBlocking { shelveChangesManager.scheduleShelvesLoading().await() }
    shelveChangesManager.loadState(element)
    shelfDir!!.refresh(false, true)

    assertFalse(shelveChangesManager.recycledShelvedChangeLists.isEmpty())
    val calendarTime = calendar.time
    val datePresentation = DateFormatUtil.formatDate(calendarTime)
    assertTrue(calendar.get(Calendar.YEAR) < TEST_YEAR, "Calendar date is: $datePresentation")
    debug(datePresentation)
    shelveChangesManager.cleanUnshelved(calendar.timeInMillis)
    PlatformTestUtil.saveProject(project, true)
    shelfDir.refresh(false, true)
    afterDir!!.refresh(false, true)
    assertFalse(shelveChangesManager.recycledShelvedChangeLists.isEmpty())
    runInEdtAndWait { PlatformTestUtil.assertDirectoriesEqual(afterDir, shelfDir) }
  }
}
