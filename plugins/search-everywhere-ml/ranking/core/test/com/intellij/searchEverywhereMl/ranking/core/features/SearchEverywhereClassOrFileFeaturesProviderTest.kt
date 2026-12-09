package com.intellij.searchEverywhereMl.ranking.core.features

import com.intellij.internal.statistic.local.FileTypeUsageSummary
import com.intellij.mock.MockPsiFile
import com.intellij.openapi.application.EDT
import com.intellij.mock.MockVirtualFile
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.history.EditorHistoryManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiManager
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereClassOrFileFeaturesProvider.Fields.ALL_INITIAL_LETTERS_MATCH_DATA_KEY
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereClassOrFileFeaturesProvider.Fields.DIRECTORY_DEPTH_DATA_KEY
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereClassOrFileFeaturesProvider.Fields.FILETYPE_USAGE_RATIO_DATA_KEY
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereClassOrFileFeaturesProvider.Fields.FILETYPE_USAGE_RATIO_TO_MAX_DATA_KEY
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereClassOrFileFeaturesProvider.Fields.FILETYPE_USAGE_RATIO_TO_MIN_DATA_KEY
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereClassOrFileFeaturesProvider.Fields.FILETYPE_USED_IN_LAST_DAY_DATA_KEY
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereClassOrFileFeaturesProvider.Fields.FILETYPE_USED_IN_LAST_HOUR_DATA_KEY
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereClassOrFileFeaturesProvider.Fields.FILETYPE_USED_IN_LAST_MINUTE_DATA_KEY
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereClassOrFileFeaturesProvider.Fields.FILETYPE_USED_IN_LAST_MONTH_DATA_KEY
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereClassOrFileFeaturesProvider.Fields.IS_OPENED_DATA_KEY
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereClassOrFileFeaturesProvider.Fields.IS_SAME_MODULE_DATA_KEY
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereClassOrFileFeaturesProvider.Fields.RECENT_INDEX_DATA_KEY
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereClassOrFileFeaturesProvider.Fields.TIME_SINCE_LAST_FILETYPE_USAGE_DATA_KEY
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereClassOrFileFeaturesProvider.Fields.TIME_SINCE_LAST_MODIFICATION_DATA_KEY
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereClassOrFileFeaturesProvider.Fields.WAS_MODIFIED_IN_LAST_DAY_DATA_KEY
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereClassOrFileFeaturesProvider.Fields.WAS_MODIFIED_IN_LAST_HOUR_DATA_KEY
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereClassOrFileFeaturesProvider.Fields.WAS_MODIFIED_IN_LAST_MINUTE_DATA_KEY
import com.intellij.searchEverywhereMl.ranking.core.features.SearchEverywhereClassOrFileFeaturesProvider.Fields.WAS_MODIFIED_IN_LAST_MONTH_DATA_KEY
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.Time
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test
import java.nio.charset.StandardCharsets


@TestApplication
internal class SearchEverywhereClassOrFileFeaturesProviderTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val project get() = projectFixture.get()
  private val testFilesFixture = projectFixture.testFilesFixture()
  private val testFiles by testFilesFixture
  private val featuresProvider by projectFixture.featuresProviderFixture(SearchEverywhereClassOrFileFeaturesProvider::class.java)
  private val fileFeatures by projectFixture.fileFeaturesFixture(testFilesFixture)

  @Test
  fun `test file type usage ratio for the most popular file type`() {
    fileFeatures.mockedFileStatsProvider
      .setStats(fileFeatures.testFile.virtualFile.fileType.name, FileTypeUsageSummary(7, fileFeatures.lastDay))
      .setStats("Python", FileTypeUsageSummary(2, fileFeatures.lastDay))
      .setStats("XML", FileTypeUsageSummary(1, fileFeatures.lastMinute))

    val expectedValues = listOf(
      FILETYPE_USAGE_RATIO_DATA_KEY.with(0.7),
      FILETYPE_USAGE_RATIO_TO_MAX_DATA_KEY.with(1.0),
      FILETYPE_USAGE_RATIO_TO_MIN_DATA_KEY.with(7.0),
    )

    featuresProvider.checkThatFeatures()
      .ofElement(fileFeatures.testFile)
      .isEqualTo(expectedValues)
  }

  @Test
  fun `test file type usage ratio for the least popular file type`() {
    fileFeatures.mockedFileStatsProvider
      .setStats(fileFeatures.testFile.virtualFile.fileType.name, FileTypeUsageSummary(1, fileFeatures.lastDay))
      .setStats("Python", FileTypeUsageSummary(2, fileFeatures.lastDay))
      .setStats("XML", FileTypeUsageSummary(7, fileFeatures.lastMinute))

    val expectedValues = listOf(
      FILETYPE_USAGE_RATIO_DATA_KEY.with(0.1),
      FILETYPE_USAGE_RATIO_TO_MAX_DATA_KEY.with(featuresProvider.roundDouble(1.0 / 7.0)),
      FILETYPE_USAGE_RATIO_TO_MIN_DATA_KEY.with(1.0),
    )

    featuresProvider.checkThatFeatures()
      .ofElement(fileFeatures.testFile)
      .isEqualTo(expectedValues)
  }

  @Test
  fun testFileTypeUsedInLastMinute() {
    fileFeatures.mockedFileStatsProvider.setStats(fileFeatures.testFile.virtualFile.fileType.name, FileTypeUsageSummary(1, fileFeatures.lastMinute))

    val expectedValues = listOf(
      FILETYPE_USAGE_RATIO_DATA_KEY.with(1.0),
      TIME_SINCE_LAST_FILETYPE_USAGE_DATA_KEY.with(fileFeatures.currentTime - fileFeatures.lastMinute),

      FILETYPE_USED_IN_LAST_MINUTE_DATA_KEY.with(true),
      FILETYPE_USED_IN_LAST_HOUR_DATA_KEY.with(true),
      FILETYPE_USED_IN_LAST_DAY_DATA_KEY.with(true),
      FILETYPE_USED_IN_LAST_MONTH_DATA_KEY.with(true),
    )

    featuresProvider.checkThatFeatures()
      .ofElement(fileFeatures.testFile)
      .withCurrentTime(fileFeatures.currentTime)
      .isEqualTo(expectedValues)
  }

  @Test
  fun testFileTypeUsedInLastHour() {
    fileFeatures.mockedFileStatsProvider.setStats(fileFeatures.testFile.virtualFile.fileType.name, FileTypeUsageSummary(1, fileFeatures.lastHour))

    val expectedValues = listOf(
      FILETYPE_USAGE_RATIO_DATA_KEY.with(1.0),
      TIME_SINCE_LAST_FILETYPE_USAGE_DATA_KEY.with(fileFeatures.currentTime - fileFeatures.lastHour),

      FILETYPE_USED_IN_LAST_MINUTE_DATA_KEY.with(false),
      FILETYPE_USED_IN_LAST_HOUR_DATA_KEY.with(true),
      FILETYPE_USED_IN_LAST_DAY_DATA_KEY.with(true),
      FILETYPE_USED_IN_LAST_MONTH_DATA_KEY.with(true),
    )

    featuresProvider.checkThatFeatures()
      .ofElement(fileFeatures.testFile)
      .withCurrentTime(fileFeatures.currentTime)
      .isEqualTo(expectedValues)
  }

  @Test
  fun testFileTypeUsedInLastDay() {
    fileFeatures.mockedFileStatsProvider.setStats(fileFeatures.testFile.virtualFile.fileType.name, FileTypeUsageSummary(1, fileFeatures.lastDay))

    val expectedValues = listOf(
      FILETYPE_USAGE_RATIO_DATA_KEY.with(1.0),
      TIME_SINCE_LAST_FILETYPE_USAGE_DATA_KEY.with(fileFeatures.currentTime - fileFeatures.lastDay),

      FILETYPE_USED_IN_LAST_MINUTE_DATA_KEY.with(false),
      FILETYPE_USED_IN_LAST_HOUR_DATA_KEY.with(false),
      FILETYPE_USED_IN_LAST_DAY_DATA_KEY.with(true),
      FILETYPE_USED_IN_LAST_MONTH_DATA_KEY.with(true),
    )

    featuresProvider.checkThatFeatures()
      .ofElement(fileFeatures.testFile)
      .withCurrentTime(fileFeatures.currentTime)
      .isEqualTo(expectedValues)
  }

  @Test
  fun testFileTypeUsedInLastMonth() {
    fileFeatures.mockedFileStatsProvider.setStats(fileFeatures.testFile.virtualFile.fileType.name, FileTypeUsageSummary(1, fileFeatures.lastMonth))

    val expectedValues = listOf(
      FILETYPE_USAGE_RATIO_DATA_KEY.with(1.0),
      TIME_SINCE_LAST_FILETYPE_USAGE_DATA_KEY.with(fileFeatures.currentTime - fileFeatures.lastMonth),

      FILETYPE_USED_IN_LAST_MINUTE_DATA_KEY.with(false),
      FILETYPE_USED_IN_LAST_HOUR_DATA_KEY.with(false),
      FILETYPE_USED_IN_LAST_DAY_DATA_KEY.with(false),
      FILETYPE_USED_IN_LAST_MONTH_DATA_KEY.with(true),
    )

    featuresProvider.checkThatFeatures()
      .ofElement(fileFeatures.testFile)
      .withCurrentTime(fileFeatures.currentTime)
      .isEqualTo(expectedValues)
  }

  @Test
  fun testFileTypeNeverUsed() {
    fileFeatures.mockedFileStatsProvider.clearStats()

    // We expect these features will not be reported
    val features = listOf(
      FILETYPE_USAGE_RATIO_DATA_KEY,
      TIME_SINCE_LAST_FILETYPE_USAGE_DATA_KEY,

      FILETYPE_USED_IN_LAST_MINUTE_DATA_KEY,
      FILETYPE_USED_IN_LAST_HOUR_DATA_KEY,
      FILETYPE_USED_IN_LAST_DAY_DATA_KEY,
      FILETYPE_USED_IN_LAST_MONTH_DATA_KEY,
    )

    featuresProvider.checkThatFeatures()
      .ofElement(fileFeatures.testFile)
      .withoutFeatures(features)
  }

  @Test
  fun testFileInDifferentModule() {
    var openedFile: VirtualFile? = null
    var foundFile: VirtualFile? = null

    testFiles.module("testModuleA") {
      source {
        file("fileA.java") { openedFile = it }
      }
    }

    testFiles.module("testModuleB") {
      source {
        file("fileB.java") { foundFile = it }
      }
    }

    timeoutRunBlocking { withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).openFile(openedFile!!, true) } }

    val psiFile = with(testFiles) { foundFile!!.toPsi() }
    featuresProvider.checkThatFeature(IS_SAME_MODULE_DATA_KEY)
      .ofElement(psiFile)
      .isEqualTo(false)
  }

  @Test
  fun testFileInTheSameModule() {
    var openedFile: VirtualFile? = null
    var foundFile: VirtualFile? = null

    testFiles.module {
      source {
        file("fileA.java") { openedFile = it }
        file("fileB.java") { foundFile = it }
      }
    }

    timeoutRunBlocking { withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).openFile(openedFile!!, true) } }

    val psiFile = with(testFiles) { foundFile!!.toPsi() }
    featuresProvider.checkThatFeature(IS_SAME_MODULE_DATA_KEY)
      .ofElement(psiFile)
      .isEqualTo(true)
  }

  @Test
  fun `test if same module is reported for directories`() {
    var openedFile: VirtualFile? = null
    var foundDirectory: VirtualFile? = null

    testFiles.module {
      source {
        file("fileA.java") { openedFile = it }
        directory("directory") { foundDirectory = it }
      }
    }

    timeoutRunBlocking { withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).openFile(openedFile!!, true) } }

    val psiFile = with(testFiles) { foundDirectory!!.toPsi() }
    featuresProvider.checkThatFeature(IS_SAME_MODULE_DATA_KEY)
      .ofElement(psiFile)
      .isEqualTo(true)

  }

  @Test
  fun `test root distance for file in package`() {
    var foundFile: VirtualFile? = null

    testFiles.module {
      source {
        createPackage("a.b.c.d") {
          file("file.txt") { foundFile = it }
        }
      }
    }

    val expected = listOf(
      DIRECTORY_DEPTH_DATA_KEY.with(4)
    )

    val psiFile = with(testFiles) { foundFile!!.toPsi() }
    featuresProvider.checkThatFeatures()
      .ofElement(psiFile)
      .isEqualTo(expected)
  }

  @Test
  fun `test root distance is 0 for root files`() {
    var foundFile: VirtualFile? = null

    testFiles.module {
      source {
        file("file.txt") { foundFile = it }
      }
    }

    val expected = listOf(
      DIRECTORY_DEPTH_DATA_KEY.with(0)
    )

    val psiFile = with(testFiles) { foundFile!!.toPsi() }
    featuresProvider.checkThatFeatures()
      .ofElement(psiFile)
      .isEqualTo(expected)
  }

  @Test
  fun `test root distance is reported for directories`() {
    var foundFile: VirtualFile? = null

    testFiles.module {
      source {
        createPackage("a.b.c") {
          directory("dir") { foundFile = it }
        }
      }
    }

    val expected = listOf(
      DIRECTORY_DEPTH_DATA_KEY.with(3)
    )

    val psiFile = with(testFiles) { foundFile!!.toPsi() }
    featuresProvider.checkThatFeatures()
      .ofElement(psiFile)
      .isEqualTo(expected)
  }

  @Test
  fun `test modified in last minute`() {
    val file = createFileWithModTimestamp(fileFeatures.lastMinute)

    val expectedValues = listOf(
      TIME_SINCE_LAST_MODIFICATION_DATA_KEY.with(fileFeatures.currentTime - fileFeatures.lastMinute),

      WAS_MODIFIED_IN_LAST_MINUTE_DATA_KEY.with(true),
      WAS_MODIFIED_IN_LAST_HOUR_DATA_KEY.with(true),
      WAS_MODIFIED_IN_LAST_DAY_DATA_KEY.with(true),
      WAS_MODIFIED_IN_LAST_MONTH_DATA_KEY.with(true),
    )

    featuresProvider.checkThatFeatures()
      .ofElement(file)
      .withCurrentTime(fileFeatures.currentTime)
      .isEqualTo(expectedValues)
  }

  @Test
  fun `test modified in last hour`() {
    val file = createFileWithModTimestamp(fileFeatures.lastHour)

    val expectedValues = listOf(
      TIME_SINCE_LAST_MODIFICATION_DATA_KEY.with(fileFeatures.currentTime - fileFeatures.lastHour),

      WAS_MODIFIED_IN_LAST_MINUTE_DATA_KEY.with(false),
      WAS_MODIFIED_IN_LAST_HOUR_DATA_KEY.with(true),
      WAS_MODIFIED_IN_LAST_DAY_DATA_KEY.with(true),
      WAS_MODIFIED_IN_LAST_MONTH_DATA_KEY.with(true),
    )

    featuresProvider.checkThatFeatures()
      .ofElement(file)
      .withCurrentTime(fileFeatures.currentTime)
      .isEqualTo(expectedValues)
  }

  @Test
  fun `test modified in last day`() {
    val file = createFileWithModTimestamp(fileFeatures.lastDay)

    val expectedValues = listOf(
      TIME_SINCE_LAST_MODIFICATION_DATA_KEY.with(fileFeatures.currentTime - fileFeatures.lastDay),

      WAS_MODIFIED_IN_LAST_MINUTE_DATA_KEY.with(false),
      WAS_MODIFIED_IN_LAST_HOUR_DATA_KEY.with(false),
      WAS_MODIFIED_IN_LAST_DAY_DATA_KEY.with(true),
      WAS_MODIFIED_IN_LAST_MONTH_DATA_KEY.with(true),
    )

    featuresProvider.checkThatFeatures()
      .ofElement(file)
      .withCurrentTime(fileFeatures.currentTime)
      .isEqualTo(expectedValues)
  }

  @Test
  fun `test modified in last month`() {
    val file = createFileWithModTimestamp(fileFeatures.lastMonth)

    val expectedValues = listOf(
      TIME_SINCE_LAST_MODIFICATION_DATA_KEY.with(fileFeatures.currentTime - fileFeatures.lastMonth),

      WAS_MODIFIED_IN_LAST_MINUTE_DATA_KEY.with(false),
      WAS_MODIFIED_IN_LAST_HOUR_DATA_KEY.with(false),
      WAS_MODIFIED_IN_LAST_DAY_DATA_KEY.with(false),
      WAS_MODIFIED_IN_LAST_MONTH_DATA_KEY.with(true),
    )

    featuresProvider.checkThatFeatures()
      .ofElement(file)
      .withCurrentTime(fileFeatures.currentTime)
      .isEqualTo(expectedValues)
  }

  @Test
  fun `test modified later than month`() {
    val modTime = fileFeatures.lastMonth - Time.DAY
    val file = createFileWithModTimestamp(modTime)

    val expectedValues = listOf(
      TIME_SINCE_LAST_MODIFICATION_DATA_KEY.with(fileFeatures.currentTime - modTime),

      WAS_MODIFIED_IN_LAST_MINUTE_DATA_KEY.with(false),
      WAS_MODIFIED_IN_LAST_HOUR_DATA_KEY.with(false),
      WAS_MODIFIED_IN_LAST_DAY_DATA_KEY.with(false),
      WAS_MODIFIED_IN_LAST_MONTH_DATA_KEY.with(false),
    )

    featuresProvider.checkThatFeatures()
      .ofElement(file)
      .withCurrentTime(fileFeatures.currentTime)
      .isEqualTo(expectedValues)
  }

  @Test
  fun `test recent index of never opened file is -1`() {
    prepareForRecentIndexTest()

    featuresProvider.checkThatFeature(RECENT_INDEX_DATA_KEY)
      .ofElement(fileFeatures.testFile)
      .isEqualTo(-1)
  }

  @Test
  fun `test most recent file index is 1`() {
    val openedFiles = prepareForRecentIndexTest()

    featuresProvider.checkThatFeature(RECENT_INDEX_DATA_KEY)
      .ofElement(openedFiles.last()) // last opened file (i.e., the most recent)
      .isEqualTo(1)
  }

  @Test
  fun `test oldest file index is equal to index length`() {
    val openedFiles = prepareForRecentIndexTest()
    val expectedIndex = openedFiles.size

    featuresProvider.checkThatFeature(RECENT_INDEX_DATA_KEY)
      .ofElement(openedFiles.first()) // First opened file (i.e. the oldest)
      .isEqualTo(expectedIndex)
  }

  @Test
  fun `test is opened`() {
    featuresProvider.checkThatFeature(IS_OPENED_DATA_KEY)
      .ofElement(fileFeatures.testFile)
      .changes(false, true)
      .after { timeoutRunBlocking { withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).openFile(it.virtualFile, false) } } }
  }

  @Test
  fun `test all initial letters match is true on PascalCase`() {
    val file = MockPsiFile(MockVirtualFile("PascalCaseFile.kt"), testFiles.psiManager)
    featuresProvider.checkThatFeature(ALL_INITIAL_LETTERS_MATCH_DATA_KEY)
      .ofElement(file)
      .withQuery("PCF")
      .isEqualTo(true)
  }

  @Test
  fun `test all initial letters match is true on camelCase`() {
    val file = MockPsiFile(MockVirtualFile("camelCaseFile.kt"), testFiles.psiManager)
    featuresProvider.checkThatFeature(ALL_INITIAL_LETTERS_MATCH_DATA_KEY)
      .ofElement(file)
      .withQuery("CCF")
      .isEqualTo(true)
  }

  @Test
  fun `test all initial letters match is true on snake_case`() {
    val file = MockPsiFile(MockVirtualFile("snake_case_file.py"), testFiles.psiManager)
    featuresProvider.checkThatFeature(ALL_INITIAL_LETTERS_MATCH_DATA_KEY)
      .ofElement(file)
      .withQuery("SCF")
      .isEqualTo(true)
  }

  private fun createFileWithModTimestamp(modificationTimestamp: Long): PsiFileSystemItem {
    val mockVirtualFile = object : MockVirtualFile("file.txt") {
      override fun getTimeStamp(): Long {
        return modificationTimestamp
      }
    }

    return MockPsiFile(mockVirtualFile, testFiles.psiManager)
  }

  private fun prepareForRecentIndexTest(numberOfFiles: Int = 3): List<PsiFileSystemItem> {
    closeAllOpenedFiles()
    EditorHistoryManager.getInstance(project).removeAllFiles()

    val fileEditorManager = FileEditorManager.getInstance(project)
    val files = (1..numberOfFiles).map {
      val file = testFiles.createTempVirtualFile("file$it.txt", null, "", StandardCharsets.UTF_8)
      MockPsiFile(file, PsiManager.getInstance(project))
    }
    for (file in files) {
      timeoutRunBlocking { withContext(Dispatchers.EDT) { fileEditorManager.openFile(file.virtualFile, true) } }
    }
    return files
  }

  private fun closeAllOpenedFiles() {
    val editor = FileEditorManager.getInstance(project)
    timeoutRunBlocking { withContext(Dispatchers.EDT) { editor.openFiles.forEach { editor.closeFile(it) } } }
  }
}
