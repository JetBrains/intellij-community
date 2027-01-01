// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.coverage.actions

import com.intellij.coverage.CoverageBundle
import com.intellij.coverage.CoverageEngine
import com.intellij.coverage.CoverageIntegrationFixture.Companion.SIMPLE_IJ_REPORT_PATH
import com.intellij.coverage.CoverageIntegrationFixture.Companion.SIMPLE_JACOCO_REPORT_PATH
import com.intellij.coverage.CoverageIntegrationFixture.Companion.SIMPLE_XML_REPORT_PATH
import com.intellij.coverage.CoverageRunner
import com.intellij.coverage.coverageIntegrationFixture
import com.intellij.coverage.coverageProjectFixture
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.fileChooser.FileChooserDialog
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.impl.FileChooserFactoryImpl
import com.intellij.openapi.fileChooser.impl.FileChooserUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.replaceService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.Component
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.seconds

/**
 * The extensions of the data files that the coverage runners of the Java coverage plugin load.
 */
private val SUPPORTED_EXTENSIONS = listOf("exec", "ic", "xml")

/**
 * The import of a report loads the coverage data in the background, and the first load is slow.
 */
private val IMPORT_TIMEOUT = 30.seconds

/**
 * Tests the `ImportCoverage` action. A [TestFileChooser] selects the files, because a test cannot show the file chooser of the IDE.
 */
@TestApplication
class ExternalReportImportActionTest {
  companion object {
    private val projectFixture = coverageProjectFixture()
  }

  private val coverage by coverageIntegrationFixture(projectFixture)
  private val project get() = projectFixture.get()

  @TestDisposable
  lateinit var disposable: Disposable

  @TempDir
  lateinit var tempDir: Path

  @Test
  fun `test import shows an error for a file with an unsupported extension`(): Unit = timeoutRunBlocking {
    val chooser = replaceFileChooser(createFile("index.html", "<html></html>"))

    performImportAction()

    chooser.assertShownError("index.html")
    coverage.assertNoSuites()
  }

  @Test
  fun `test import shows one error that names each unsupported file`(): Unit = timeoutRunBlocking {
    val chooser = replaceFileChooser(createFile("index.html", "<html></html>"), createFile("notes.txt", "notes"))

    performImportAction()

    chooser.assertShownError("index.html", "notes.txt")
    coverage.assertNoSuites()
  }

  @Test
  fun `test import shows an error for an XML file that is not a coverage report`(): Unit = timeoutRunBlocking {
    val chooser = replaceFileChooser(createFile("pom.xml", "<project/>"))

    performImportAction()

    chooser.assertShownError("pom.xml")
    coverage.assertNoSuites()
  }

  @Test
  fun `test import shows an error for an exec file that is not a JaCoCo report`(): Unit = timeoutRunBlocking {
    val chooser = replaceFileChooser(createFile("broken.exec", "not a JaCoCo report"))

    performImportAction()

    chooser.assertShownError("broken.exec")
    coverage.assertNoSuites()
  }

  @Test
  fun `test import shows an error for a selection with one unsupported file`(): Unit = timeoutRunBlocking {
    val report = copyToTempDir(SIMPLE_IJ_REPORT_PATH)
    val chooser = replaceFileChooser(report, createFile("index.html", "<html></html>"))

    performImportAction()

    val error = chooser.assertShownError("index.html")
    Assertions.assertFalse(report.name in error, "The error must not name the supported file: $error")
    coverage.assertNoSuites()
  }

  @Test
  fun `test import does not show the failure of a coverage runner as an error of the user`(): Unit = timeoutRunBlocking {
    CoverageRunner.EP_NAME.point.registerExtension(FailingCoverageRunner(), disposable)
    val chooser = replaceFileChooser(createFile("report.failing", ""))

    val failure = try {
      performImportAction()
      null
    }
    catch (e: CoverageRunnerFailure) {
      e
    }

    Assertions.assertNotNull(failure, "The failure of the coverage runner must reach the caller of the action")
    Assertions.assertEquals(emptyList<String>(), chooser.shownErrors)
    coverage.assertNoSuites()
  }

  @Test
  fun `test import opens an IntelliJ report`(): Unit = timeoutRunBlocking(IMPORT_TIMEOUT) {
    assertImportOpens(SIMPLE_IJ_REPORT_PATH)
  }

  @Test
  fun `test import opens a JaCoCo report`(): Unit = timeoutRunBlocking(IMPORT_TIMEOUT) {
    assertImportOpens(SIMPLE_JACOCO_REPORT_PATH)
  }

  @Test
  fun `test import opens an XML report`(): Unit = timeoutRunBlocking(IMPORT_TIMEOUT) {
    assertImportOpens(SIMPLE_XML_REPORT_PATH)
  }

  @Test
  fun `test import does nothing when the user cancels the file chooser`(): Unit = timeoutRunBlocking {
    val chooser = replaceFileChooser()

    performImportAction()

    Assertions.assertEquals(1, chooser.shownCount, "The import must open the file chooser")
    Assertions.assertEquals(emptyList<String>(), chooser.shownErrors)
    coverage.assertNoSuites()
  }

  @Test
  fun `test file chooser names the import and the supported extensions`(): Unit = timeoutRunBlocking {
    val chooser = replaceFileChooser()

    performImportAction()

    val descriptor = chooser.descriptor
    val defaultTitle = FileChooserDescriptorFactory.multiFiles().title
    Assertions.assertNotEquals(defaultTitle, descriptor.title, "The file chooser must have its own title")
    Assertions.assertEquals(CoverageBundle.message("coverage.import.report.chooser.title"), descriptor.title)
    val description = descriptor.description.orEmpty()
    for (extension in SUPPORTED_EXTENSIONS) {
      Assertions.assertTrue(".$extension" in description, "The description must name .$extension: $description")
    }
  }

  private suspend fun assertImportOpens(reportPath: String) {
    coverage.assertNoSuites()
    val report = copyToTempDir(reportPath)
    val chooser = replaceFileChooser(report)

    withContext(Dispatchers.EDT) {
      coverage.waitSuiteProcessing { invokeImportAction() }
    }

    Assertions.assertEquals(emptyList<String>(), chooser.shownErrors)
    val suite = coverage.manager.activeSuites().single().suites.single()
    Assertions.assertTrue(FileUtil.pathsEqual(report.path, suite.coverageDataFileName), suite.coverageDataFileName)
  }

  private suspend fun performImportAction() {
    withContext(Dispatchers.EDT) {
      invokeImportAction()
    }
  }

  private fun invokeImportAction() {
    val action = ActionUtil.getAction("ImportCoverage")!!
    val event = TestActionEvent.createTestEvent(action, SimpleDataContext.getProjectContext(project))
    action.actionPerformed(event)
  }

  /**
   * Replaces the file chooser of the IDE with a [TestFileChooser], in which the user selects [files].
   */
  private fun replaceFileChooser(vararg files: VirtualFile): TestFileChooser {
    val chooser = TestFileChooser(files.toList())
    val factory = object : FileChooserFactoryImpl() {
      override fun createFileChooser(descriptor: FileChooserDescriptor, project: Project?, parent: Component?): FileChooserDialog {
        chooser.descriptor = descriptor
        return chooser
      }
    }
    ApplicationManager.getApplication().replaceService(FileChooserFactory::class.java, factory, disposable)
    return chooser
  }

  private fun createFile(name: String, content: String): VirtualFile {
    val file = tempDir.resolve(name)
    file.writeText(content)
    return checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file))
  }

  private fun copyToTempDir(reportPath: String): VirtualFile {
    val report = Path.of(reportPath)
    val copy = Files.copy(report, tempDir.resolve(report.fileName))
    return checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(copy))
  }
}

/**
 * A file chooser in which the user selects [selection] and confirms the selection.
 *
 * It handles the selection as the universal file chooser and `FileChooserDialogImpl.doOKAction` do.
 * It drops a file that the descriptor does not accept, and it closes with no message when no file remains.
 * It validates the other files with the descriptor. [shownErrors] gets the message of a validation error that the descriptor shows.
 * The chooser then returns no file. It rethrows each other validation error.
 */
private class TestFileChooser(private val selection: List<VirtualFile>) : FileChooserDialog {
  lateinit var descriptor: FileChooserDescriptor
  var shownCount: Int = 0
    private set
  val shownErrors: MutableList<String> = ArrayList()

  override fun choose(project: Project?, vararg toSelect: VirtualFile?): Array<VirtualFile> {
    shownCount++
    val chosenFiles = FileChooserUtil.getChosenFiles(descriptor, selection).toTypedArray()
    if (chosenFiles.isEmpty()) return VirtualFile.EMPTY_ARRAY
    try {
      descriptor.validateSelectedFiles(chosenFiles)
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      if (!descriptor.isValidationErrorShown(e)) throw e
      shownErrors += e.message.orEmpty()
      return VirtualFile.EMPTY_ARRAY
    }
    return chosenFiles
  }

  /**
   * Asserts that the file chooser showed one error, and that the error names [rejectedFiles] and the supported extensions.
   */
  fun assertShownError(vararg rejectedFiles: String): String {
    Assertions.assertEquals(1, shownErrors.size, "The file chooser must show one error, but it showed $shownErrors")
    val error = shownErrors.single()
    for (file in rejectedFiles) {
      Assertions.assertTrue(file in error, "The error must name $file: $error")
    }
    for (extension in SUPPORTED_EXTENSIONS) {
      Assertions.assertTrue(".$extension" in error, "The error must name .$extension: $error")
    }
    return error
  }
}

/**
 * A coverage runner that fails when the import asks whether it can load a file.
 */
private class FailingCoverageRunner : CoverageRunner() {
  override fun getPresentableName() = "Failing"

  override fun getId() = "failing"

  override fun getDataFileExtension() = "failing"

  override fun acceptsCoverageEngine(engine: CoverageEngine) = false

  override fun canBeLoaded(candidate: Path): Boolean = throw CoverageRunnerFailure()
}

private class CoverageRunnerFailure : RuntimeException("The coverage runner failed")
