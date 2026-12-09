package com.intellij.searchEverywhereMl.ranking.core.features

import com.intellij.internal.statistic.local.FileTypeUsageSummaryProvider
import com.intellij.internal.statistic.local.TestFileTypeUsageSummaryProvider
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.history.EditorHistoryManager
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiFileSystemItem
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Gives a text file and the file type usage statistics of [project] to a test of a file features provider.
 *
 * The times go back from 2020-12-31 23:59 in the system time zone.
 * After the test, the fixture clears the editor history and the file type usage statistics of [project].
 */
internal class FileFeaturesFixture(private val project: Project, private val testFiles: TestFilesFixture) {
  val testFile: PsiFileSystemItem by lazy {
    with(testFiles) {
      val dir = createTempDir("testFileDir")
      createTextFileInDirectory(dir, "testFile.txt").toPsi()
    }
  }

  val mockedFileStatsProvider
    get() = project.service<FileTypeUsageSummaryProvider>() as TestFileTypeUsageSummaryProvider

  val currentTime: Long
  val lastMinute: Long
  val lastHour: Long
  val lastDay: Long
  val lastMonth: Long

  init {
    val localDt = LocalDateTime.of(2020, 12, 31, 23, 59)
    localDt.atZone(ZoneId.systemDefault()).let {
      currentTime = it.toInstant().toEpochMilli()
      lastMinute = it.minusMinutes(1).toInstant().toEpochMilli()
      lastHour = it.minusHours(1).toInstant().toEpochMilli()
      lastDay = it.minusDays(1).toInstant().toEpochMilli()
      lastMonth = it.minusWeeks(4).toInstant().toEpochMilli()
    }
  }

  private fun createTextFileInDirectory(parentDir: File, filename: String): VirtualFile = with(testFiles) {
    val vfManager = VirtualFileManager.getInstance()

    val file = ReadAction.computeBlocking<PsiFile, Throwable> {
      PsiFileFactory.getInstance(project).createFileFromText(filename, PlainTextFileType.INSTANCE, "")
    }
    val psiDirectory = parentDir.toPsi()
    WriteAction.computeAndWait<Unit, Nothing> {
      psiDirectory.add(file)
    }

    vfManager.refreshAndFindFileByUrl(psiDirectory.virtualFile.url + "/${file.name}")!!
  }
}

/** Creates a [FileFeaturesFixture] for the project of this fixture. It creates its files with [testFilesFixture]. */
internal fun TestFixture<Project>.fileFeaturesFixture(
  testFilesFixture: TestFixture<TestFilesFixture>,
): TestFixture<FileFeaturesFixture> = testFixture {
  val project = this@fileFeaturesFixture.init()
  val fixture = FileFeaturesFixture(project, testFilesFixture.init())
  initialized(fixture) {
    withContext(Dispatchers.EDT) {
      EditorHistoryManager.getInstance(project).removeAllFiles()
    }
    fixture.mockedFileStatsProvider.clearStats()
  }
}
