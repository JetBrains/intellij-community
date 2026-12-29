// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.packaging

import com.intellij.notification.NotificationAction
import com.intellij.python.sdk.backend.writeRequirementsPath
import com.intellij.python.sdk.backend.requirementsPath
import com.intellij.notification.NotificationGroup
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.writeCommandAction
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.UnknownFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.io.toNioPathOrNull
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.toNioPathOrNull
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.psi.PsiManager
import com.intellij.psi.search.DelegatingGlobalSearchScope
import com.intellij.psi.search.FileTypeIndex
import com.intellij.psi.search.ProjectScope
import com.intellij.python.pyproject.model.evolution.getInterpreter
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.PySdkBundle
import com.intellij.python.sdk.backend.evolution.showInterpreterPopup
import com.intellij.ui.components.dialog
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.bindItem
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.jetbrains.python.PyBundle
import com.jetbrains.python.PyInternalExecApi
import com.jetbrains.python.PyPsiPackageUtil
import com.jetbrains.python.packaging.common.PythonPackage
import com.jetbrains.python.packaging.management.PythonPackageManager
import com.jetbrains.python.packaging.requirementsTxt.PyRequirementsSyncService
import com.jetbrains.python.packaging.requirementsTxt.PythonRequirementTxtSdkUtils
import com.jetbrains.python.packaging.utils.PyPackageCoroutine
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.containsFile
import com.jetbrains.python.project.contentRoots
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.statistics.SyncPythonRequirementsIdsHolder.Companion.ANALYZE_ENTRIES_IN_REQUIREMENTS_FILE_FAILED
import com.jetbrains.python.statistics.SyncPythonRequirementsIdsHolder.Companion.CREATE_REQUIREMENTS_FILE_FAILED
import com.jetbrains.python.statistics.SyncPythonRequirementsIdsHolder.Companion.NO_INTERPRETER_CONFIGURED
import com.jetbrains.python.statistics.SyncPythonRequirementsIdsHolder.Companion.SOME_REQUIREMENTS_FROM_BASE_FILES_WERE_NOT_UPDATED
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import java.nio.file.Path

private val PYTHON_EXTENSIONS = listOf("py", "ipynb")

private fun pythonFileTypes(): List<FileType> {
  val fileTypeManager = FileTypeManager.getInstance()
  return PYTHON_EXTENSIONS.map { fileTypeManager.getFileTypeByExtension(it) }.filter { it !== UnknownFileType.INSTANCE }
}

/**
 * Holder class for generated requirements.
 * @param currentFileOutput content of existing requirements file, if any, with added missing entries
 * @param baseFilesOutput content of base files, referenced from the original file
 * @param unhandledLines lines that we failed to analyze
 * @param unchangedInBaseFiles packages with different versions to notify the user about if modification of base files is not allowed
 */
@ApiStatus.Internal

data class PyRequirementsAnalysisResult(
  val currentFileOutput: List<String>,
  val baseFilesOutput: Map<VirtualFile, List<String>>,
  val unhandledLines: List<String>,
  val unchangedInBaseFiles: List<String>,
) {
  companion object {
    fun empty(): PyRequirementsAnalysisResult = PyRequirementsAnalysisResult(emptyList(), emptyMap(), emptyList(), emptyList())
  }

  fun withImportedPackages(
    importedPackages: MutableMap<String, PythonPackage>,
    settings: PyPackageRequirementsSettings,
  ): PyRequirementsAnalysisResult {
    val newCurrentFile = currentFileOutput + importedPackages.values.map {
      if (settings.specifyVersion) "${it.presentableName}${settings.versionSpecifier.separator}${it.version}" else it.presentableName
    }
    return PyRequirementsAnalysisResult(newCurrentFile, baseFilesOutput, unhandledLines, unchangedInBaseFiles)
  }
}

private suspend fun collectImports(pyProject: PyProject, psiManager: PsiManager): Set<String> {
  val filesToProcess = readAction {
    val contentScope = object : DelegatingGlobalSearchScope(ProjectScope.getContentScope(pyProject.project), pyProject) {
      override fun contains(file: VirtualFile): Boolean = pyProject.containsFile(file)
    }
    pythonFileTypes().flatMap { FileTypeIndex.getFiles(it, contentScope) }
  }

  // Process each file in its own short read action
  val imported = mutableSetOf<String>()
  for (virtualFile in filesToProcess) {
    readAction {
      val pyFile = psiManager.findFile(virtualFile)?.viewProvider?.allFiles?.firstNotNullOfOrNull { it as? PyFile } ?: return@readAction
      addImports(pyFile, imported)
    }
  }

  return imported
}

internal class PyRequirementsSyncServiceImpl : PyRequirementsSyncService {
  override suspend fun syncWithImports(pyProject: PyProject): Unit = com.jetbrains.python.packaging.syncWithImports(pyProject)
}

internal suspend fun syncWithImports(pyProject: PyProject) {
  val project = pyProject.project
  val notificationGroup = NotificationGroupManager.getInstance().getNotificationGroup("Sync Python requirements")
  val interpreter = pyProject.getInterpreter()
  if (interpreter == null) {
    val configureSdkAction = NotificationAction.createSimpleExpiring(PySdkBundle.message("python.configure.interpreter.action")) {
      pyProject.showInterpreterPopup()
    }
    showNotification(
      notificationGroup = notificationGroup,
      type = NotificationType.ERROR,
      text = PyBundle.message("python.requirements.error.no.interpreter"),
      project = project,
      action = configureSdkAction,
      displayId = NO_INTERPRETER_CONFIGURED
    )
    return
  }
  val settings = PyPackageRequirementsSettings.getInstance(pyProject)

  if (!ApplicationManager.getApplication().isUnitTestMode) {
    val initialPath = readAction { resolveSyncDialogInitialPath(pyProject, interpreter) }
    val proceed = withContext(Dispatchers.EDT) { showSyncSettingsDialog(pyProject, settings, interpreter, initialPath) }
    if (!proceed) return
  }

  val requirementsFile = readAction { PyPackageUtil.findRequirementsTxt(pyProject) } ?: edtWriteAction {
    PythonRequirementTxtSdkUtils.createRequirementsTxtPath(pyProject, interpreter)
  }

  if (requirementsFile == null) {
    showNotification(
      notificationGroup = notificationGroup,
      type = NotificationType.WARNING,
      text = PyBundle.message("python.requirements.error.create.requirements.file"),
      project = project,
      displayId = CREATE_REQUIREMENTS_FILE_FAILED
    )
    return
  }

  val matchResult = withBackgroundProgress(project, PyBundle.message("python.requirements.analyzing.imports.title")) {
    prepareRequirementsText(pyProject, interpreter, settings)
  }

  val written = writeCommandAction(project, PyBundle.message("python.requirements.action.name")) {
    val documentManager = FileDocumentManager.getInstance()
    val document = requirementsFile.takeIf { it.isValid }?.let(documentManager::getDocument) ?: return@writeCommandAction false
    document.setText(matchResult.currentFileOutput.joinToString("\n"))
    matchResult.baseFilesOutput.forEach { (file, content) ->
      file.takeIf { it.isValid }?.let(documentManager::getDocument)?.setText(content.joinToString("\n"))
    }
    true
  }
  if (!written) {
    showNotification(
      notificationGroup = notificationGroup,
      type = NotificationType.WARNING,
      text = PyBundle.message("python.requirements.error.create.requirements.file"),
      project = project,
      displayId = CREATE_REQUIREMENTS_FILE_FAILED
    )
    return
  }
  withContext(Dispatchers.EDT) {
    requirementsFile.takeIf { it.isValid }?.let { PsiManager.getInstance(project).findFile(it) }?.navigate(true)
  }

  if (matchResult.unhandledLines.isNotEmpty()) {
    showNotification(
      notificationGroup = notificationGroup,
      type = NotificationType.WARNING,
      text = PyBundle.message("python.requirements.warning.unhandled.lines", matchResult.unhandledLines.joinToString(", ")),
      project = project,
      displayId = ANALYZE_ENTRIES_IN_REQUIREMENTS_FILE_FAILED
    )
  }
  if (matchResult.unchangedInBaseFiles.isNotEmpty()) {
    showNotification(
      notificationGroup = notificationGroup,
      type = NotificationType.INFORMATION,
      text = PyBundle.message("python.requirements.info.file.ref.dropped", matchResult.unchangedInBaseFiles.joinToString(", ")),
      project = project,
      displayId = SOME_REQUIREMENTS_FROM_BASE_FILES_WERE_NOT_UPDATED
    )
  }
}

private fun showNotification(
  notificationGroup: NotificationGroup,
  type: NotificationType,
  @NlsContexts.NotificationContent text: String,
  project: Project,
  action: NotificationAction? = null,
  displayId: String,
) {
  val notification =
    notificationGroup.createNotification(PyBundle.message("python.requirements.balloon"), text, type).setDisplayId(displayId)
  if (action != null) notification.addAction(action)
  notification.notify(project)
}


private suspend fun prepareRequirementsText(
  pyProject: PyProject,
  interpreter: PythonInterpreter,
  settings: PyPackageRequirementsSettings,
): PyRequirementsAnalysisResult {
  val packageManager = PythonPackageManager.forPythonInterpreter(interpreter)
  val psiManager = PsiManager.getInstance(pyProject.project)
  val imports = collectImports(pyProject, psiManager)
  val installedPackages = packageManager.listInstalledPackages()

  val installedByName = installedPackages.associateBy { it.name }
  val importedPackages = imports.flatMap { name ->
    val normalized = PyPackageName.normalizePackageName(name)
    val alias = PyPsiPackageUtil.moduleToPackageName(name, default = "")
    listOfNotNull(installedByName[normalized], if (alias != normalized) installedByName[alias] else null)
  }.associateByTo(mutableMapOf()) { it.name }

  val existingResult = packageManager.getRootDependenciesFile()?.virtualFile?.let { requirementsFile ->
    readAction {
      psiManager.findFile(requirementsFile)?.let { psiFile ->
        PyRequirementsFileVisitor(importedPackages, settings).visitRequirementsFile(psiFile)
      }
    }
  } ?: PyRequirementsAnalysisResult.empty()

  return existingResult.withImportedPackages(importedPackages, settings)
}

/**
 * Pre-fill the requirements file field with the SDK-persisted path if there is one, falling back
 * to the file the inspection just pointed at — so leaving the dialog untouched does not clobber
 * a working path with `null` (PY-84976). Must be called off the EDT under a read action:
 * [PyPackageUtil.findRequirementsTxt] goes through [VirtualFileManager.findFileByNioPath] and
 * [VirtualFile.findChild], which can touch the file system to refresh the VFS entry.
 */
@ApiStatus.Internal
@PyInternalExecApi
@RequiresBackgroundThread
@RequiresReadLock
fun resolveSyncDialogInitialPath(pyProject: PyProject, interpreter: PythonInterpreter): Path? =
  interpreter.requirementsPath
  ?: PyPackageUtil.findRequirementsTxt(pyProject)?.toNioPathOrNull()

@RequiresEdt
private fun showSyncSettingsDialog(
  pyProject: PyProject,
  settings: PyPackageRequirementsSettings,
  interpreter: PythonInterpreter,
  initialPath: Path?,
): Boolean {
  val initialPathString = initialPath?.toString().orEmpty()
  val project = pyProject.project
  // Scope the browse dialog to the module's content roots so the default directory is the project root,
  // not the IDE-wide last-chosen directory (PY-84976).
  val descriptor = FileChooserDescriptor(true, false, false, false, false, false)
    .withRoots(pyProject.contentRoots)
  val panel = panel {
    row(PyBundle.message("form.integrated.tools.package.requirements.file")) {
      textFieldWithBrowseButton(project = project, fileChooserDescriptor = descriptor)
        .bindText({ initialPathString }, { stringPath ->
                    // bindText fires the setter on OK even when the user did not touch the field; persisting the
                    // pre-filled value would clear the SDK path on the next open (PY-84976).
                    val normalized = stringPath.ifBlank { null }?.toNioPathOrNull()
                    if (normalized == initialPath) return@bindText
                    PyPackageCoroutine.launch(project) { interpreter.writeRequirementsPath(normalized) }
                  })
        .align(AlignX.FILL)
        .focused()
    }
    row(PyBundle.message("python.requirements.version.label")) {
      comboBox(PyRequirementsVersionSpecifierType.entries)
        .bindItem(settings::getVersionSpecifier, settings::setVersionSpecifier)
        .align(AlignX.FILL)
    }
    row {
      checkBox(PyBundle.message("python.requirements.remove.unused"))
        .bindSelected(settings::getRemoveUnused, settings::setRemoveUnused)
    }
    row {
      checkBox(PyBundle.message("python.requirements.modify.base.files"))
        .bindSelected(settings::getModifyBaseFiles, settings::setModifyBaseFiles)
    }
    row {
      checkBox(PyBundle.message("python.requirements.keep.matching.specifier"))
        .bindSelected(settings::getKeepMatchingSpecifier, settings::setKeepMatchingSpecifier)
    }
  }
  val dialog = dialog(title = PyBundle.message("python.requirements.action.name"),
                      panel = panel,
                      resizable = true,
                      project = project)


  return dialog.showAndGet()
}

private fun addImports(file: PyFile, imported: MutableSet<String>) {
  (file.importTargets.asSequence().mapNotNull { it.importedQName?.firstComponent } +
   file.fromImports.asSequence().mapNotNull { it.importSourceQName?.firstComponent })
    .forEach { imported.add(it) }
}
