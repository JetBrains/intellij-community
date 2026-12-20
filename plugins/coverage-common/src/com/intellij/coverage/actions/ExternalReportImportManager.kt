// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.coverage.actions

import com.intellij.coverage.CoverageBundle
import com.intellij.coverage.CoverageDataManager
import com.intellij.coverage.CoverageEngine
import com.intellij.coverage.CoverageLogger.logSuiteImport
import com.intellij.coverage.CoverageRunner
import com.intellij.coverage.CoverageSuite
import com.intellij.coverage.CoverageSuitesBundle
import com.intellij.coverage.ExternalCoverageWatchManager
import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Comparing
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile

@Service(Service.Level.PROJECT)
internal class ExternalReportImportManager(private val project: Project) {
  enum class Source {
    DIALOG, ACTION, EMPTY_TOOLWINDOW, FILE_OPEN, UNKNOWN
  }

  companion object {
    @JvmStatic
    fun getInstance(project: Project): ExternalReportImportManager = project.service()
  }

  fun chooseAndOpenSuites(source: Source) {
    val suites = chooseAndImportCoverageReportsFromDisc()
    if (suites.isEmpty()) return
    openSuites(suites, false, source)
  }

  fun openSuites(suites: List<CoverageSuite>, closeCurrentlyOpened: Boolean, source: Source) {
    val suitesByEngine = suites.groupBy { it.coverageEngine }

    if (closeCurrentlyOpened) {
      closeBundlesThatAreNotChosen(suitesByEngine)
    }

    for (engineSuites in suitesByEngine.values) {
      val bundle = CoverageSuitesBundle(engineSuites.toTypedArray<CoverageSuite>())
      logSuiteImport(project, bundle, source)
      CoverageDataManager.getInstance(project).chooseSuitesBundle(bundle)
    }

    if (!suites.isEmpty()) {
      ExternalCoverageWatchManager.getInstance(project).addRootsToWatch(suites)
    }
  }

  fun openSuiteFromFile(file: VirtualFile, source: Source): Boolean {
    val runner = getCoverageRunner(file) ?: return false
    // Ensure VFS timestamp is updated before reading data from the report file.
    WriteIntentReadAction.run {
      VfsUtil.markDirtyAndRefresh(false, false, false, file)
    }
    val suite = CoverageDataManager.getInstance(project).addExternalCoverageSuite(file.toNioPath(), runner) ?: return false
    openSuites(listOf(suite), false, source)
    return true
  }

  fun chooseAndImportCoverageReportsFromDisc(): List<CoverageSuite> {
    return FileChooser.chooseFiles(CoverageReportChooserDescriptor(), project, null)
             .mapNotNull { file ->
               val runner = getCoverageRunner(file) ?: return@mapNotNull null
               file to runner
             }.takeIf { it.isNotEmpty() }
             ?.also { list ->
               //ensure timestamp in vfs is updated
               WriteIntentReadAction.run {
                 VfsUtil.markDirtyAndRefresh(false, false, false, *list.map { it.first }.toTypedArray())
               }
             }
             ?.mapNotNull { (virtualFile, runner) ->
               CoverageDataManager.getInstance(project).addExternalCoverageSuite(virtualFile.toNioPath(), runner)
             } ?: emptyList()
  }

  private fun closeBundlesThatAreNotChosen(suitesByEngine: Map<CoverageEngine, List<CoverageSuite>>) {
    val activeSuites = CoverageDataManager.getInstance(project).activeSuites()
    val activeEngines = activeSuites.map { it.coverageEngine }.toHashSet()
    activeEngines.removeAll(suitesByEngine.keys)

    for (bundle in activeSuites) {
      if (bundle.coverageEngine in activeEngines) {
        CoverageDataManager.getInstance(project).closeSuitesBundle(bundle)
      }
    }
  }
}

/**
 * The file chooser descriptor of the coverage report import.
 * The title names the import. The description lists the supported file extensions.
 * The descriptor rejects a file that no coverage runner can load, and the file chooser shows an error that names the file.
 */
private class CoverageReportChooserDescriptor : FileChooserDescriptor(FileChooserDescriptorFactory.multiFiles()) {
  private val supportedExtensions = CoverageRunner.EP_NAME.extensionList
    .flatMap { it.dataFileExtensions.asList() }
    .distinct()
    .sorted()
    .joinToString { ".$it" }

  init {
    title = CoverageBundle.message("coverage.import.report.chooser.title")
    description = CoverageBundle.message("coverage.import.report.chooser.description", supportedExtensions)
    // The file chooser reports each other exception, such as the failure of a coverage runner, as an IDE error.
    withValidationErrorFilter { it is UnsupportedCoverageReportException }
  }

  override fun validateSelectedFiles(files: Array<out VirtualFile>) {
    super.validateSelectedFiles(files)
    val unsupportedFiles = files.filter { getCoverageRunner(it) == null }
    if (unsupportedFiles.isNotEmpty()) {
      val names = unsupportedFiles.joinToString { it.name }
      val message = CoverageBundle.message("coverage.import.report.unsupported.files", names, unsupportedFiles.size, supportedExtensions)
      throw UnsupportedCoverageReportException(message)
    }
  }
}

private class UnsupportedCoverageReportException(message: @NlsContexts.DialogMessage String) : Exception(message)

internal fun getCoverageRunner(file: VirtualFile): CoverageRunner? {
  for (runner in CoverageRunner.EP_NAME.extensionList) {
    for (extension in runner.dataFileExtensions) {
      if (Comparing.strEqual(file.extension, extension) && runner.canBeLoaded(file.toNioPath())) return runner
    }
  }
  return null
}
