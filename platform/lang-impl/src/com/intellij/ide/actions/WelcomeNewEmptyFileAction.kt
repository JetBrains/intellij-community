// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.ide.IdeBundle
import com.intellij.ide.scratch.RootType
import com.intellij.ide.scratch.ScratchFileCreationHelper
import com.intellij.ide.scratch.ScratchFileCreator
import com.intellij.ide.scratch.ScratchFileService
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.ide.trustedProjects.TrustedProjectsLocator
import com.intellij.ide.ui.WindowFocusFrontendService
import com.intellij.ide.util.DeleteHandler
import com.intellij.ide.welcomeScreen.WelcomeUtils
import com.intellij.idea.AppMode
import com.intellij.internal.statistic.eventLog.events.EventPair
import com.intellij.lang.Language
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.impl.FusAwareAction
import com.intellij.openapi.application.ApplicationBundle
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.command.undo.UndoUtil
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.ex.DocumentEx
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.FileSaverDescriptor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileEditor.FileEditorOpenRequest
import com.intellij.openapi.fileEditor.history.IdeDocumentHistory
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.impl.NonProjectFileWritingAccessExtension
import com.intellij.openapi.fileEditor.impl.NonProjectFileWritingAccessProvider
import com.intellij.openapi.fileEditor.workspace.EditorClosePurpose
import com.intellij.openapi.fileEditor.workspace.EditorCloseRequest
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectCloseHandler
import com.intellij.openapi.project.impl.getPostOpenEditorsDeferred
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.ui.MessageConstants.YesNoCancelResult
import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.findFile
import com.intellij.openapi.vfs.toNioPathOrNull
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.ui.UIBundle
import com.intellij.util.Consumer
import com.intellij.util.SystemProperties
import com.intellij.util.containers.toArray
import org.jetbrains.annotations.ApiStatus
import java.io.IOException
import java.nio.file.Path

private val LOG = logger<WelcomeNewEmptyFileAction>()

/**
 * The extension of the new Home file.
 * [WelcomeNewEmptyFileAction] uses it when the data context has no [WELCOME_NEW_LANGUAGE].
 * For example, the language plugin is disabled.
 */
@ApiStatus.Internal
@JvmField
val WELCOME_NEW_FILE_EXTENSION: DataKey<String> = DataKey.create("WelcomeNewFileExtension")

/**
 * The language of the new Home file.
 * [WelcomeNewEmptyFileAction] creates an empty file in this language.
 * The action does not read [CommonDataKeys.LANGUAGE], because the focused editor also sets that key.
 */
@ApiStatus.Internal
@JvmField
val WELCOME_NEW_LANGUAGE: DataKey<Language> = DataKey.create("WelcomeNewFileLanguage")

internal class WelcomeNewEmptyFileAction : DumbAwareAction(), FusAwareAction {
  override fun getActionUpdateThread() = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    val project = e.project
    e.presentation.isEnabledAndVisible = project != null && WelcomeUtils.isWelcomeProject(project)
  }

  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project ?: return
    val context = ScratchFileCreationHelper.Context()
    context.defaultRootType = WelcomeFilesRootType.Util.instance
    context.filePrefix = "Untitled"
    context.language = WELCOME_NEW_LANGUAGE.getData(e.dataContext)
    if (context.language == null) {
      context.fileExtension = WELCOME_NEW_FILE_EXTENSION.getData(e.dataContext)
    }
    else {
      context.prepareText = false
    }
    if (ScratchFileCreator.doCreateNewScratch(project, context, e.dataContext) != null) {
      rememberWelcomeNewFile(e, context.language)
    }
  }

  override fun getAdditionalUsageData(event: AnActionEvent): List<EventPair<*>> = welcomeNewFileUsageData(event)
}

@ApiStatus.Internal
class WelcomeFilesRootType : RootType("HomeFiles", "") {
  object Util {
    val instance: WelcomeFilesRootType
      get() = findByClass(WelcomeFilesRootType::class.java)

    fun isWelcomeFile(project: Project, file: VirtualFile): Boolean {
      return WelcomeUtils.isWelcomeProject(project) && instance.containsFile(file)
    }
  }
}

/**
 * Opens every Home file that has no editor after the welcome project restores its editors.
 * A file opens without the focus and does not become the selected tab.
 * A remote dev host opens nothing, because the client restores the editors.
 */
internal class WelcomeFilesReopenActivity : ProjectActivity {
  override suspend fun execute(project: Project) {
    if (AppMode.isRemoteDevHost() || !WelcomeUtils.isWelcomeProject(project)) {
      return
    }
    // null when the project opens without a frame
    val postOpenEditors = project.getPostOpenEditorsDeferred() ?: return
    postOpenEditors.await()
    if (FileEditorManagerKeys.DO_NOT_REOPEN_FILES.isIn(project)) {
      return
    }

    val root = ScratchFileService.getInstance().getVirtualFile(WelcomeFilesRootType.Util.instance) ?: return
    val files = root.children.filter { !it.isDirectory }.sortedBy { it.name }
    if (files.isEmpty()) {
      return
    }

    val fileEditorManager = FileEditorManager.getInstanceAsync(project)
    val request = FileEditorOpenRequest.defaults().withSelectAsCurrent(false)
    for (file in files) {
      if (!project.isDisposed && file.isValid && !fileEditorManager.isFileOpen(file)) {
        fileEditorManager.openFile(file, request)
      }
    }
  }
}

/**
 * Lets the user write a Home file and a standalone file that is open at Home.
 * An open file stays writable in a later session, where the access granted on the first open is gone.
 */
internal class WelcomeNonProjectFileWritingAccessExtension(private val project: Project) : NonProjectFileWritingAccessExtension {
  override fun isWritable(file: VirtualFile): Boolean {
    if (!WelcomeUtils.isWelcomeProject(project)) {
      return false
    }
    return WelcomeFilesRootType.Util.instance.containsFile(file) || FileEditorManager.getInstance(project).isFileOpen(file)
  }
}

/**
 * Asks the user to save the open Home files before the welcome project closes.
 * The application exit asks nothing, because the files stay for the next session.
 * On a split-mode host, the files are open in the client editors, and the dialogs go to the client.
 */
internal class WelcomeProjectCloseHandler : ProjectCloseHandler {
  override fun canClose(project: Project): Boolean {
    if (ApplicationManager.getApplication().isExitInProgress || !WelcomeUtils.isWelcomeProject(project)) {
      return true
    }
    val rootType = WelcomeFilesRootType.Util.instance
    val files = FileEditorManager.getInstance(project).openFilesWithRemotes.distinct().filter { rootType.containsFile(it) }
    // The dialogs get the last focused frontend window as their parent.
    return files.isEmpty() || WindowFocusFrontendService.getInstance().performActionWithFocus(true) {
      closeWelcomeFilesWithProject(project, files)
    } == true
  }
}

private fun closeWelcomeFilesWithProject(project: Project, files: List<VirtualFile>): Boolean {
  return when (askSaveWelcomeFiles(files, project)) {
    Messages.CANCEL -> false
    Messages.OK -> saveWelcomeFilesOnClose(project, files)
    else -> {
      deleteWelcomeFilesOnClose(project, files)
      true
    }
  }
}

/**
 * Asks the user to save the Home [file].
 * Returns [Messages.OK] for "Save", [Messages.NO] for "Don't save", and [Messages.CANCEL] for "Cancel".
 */
@ApiStatus.Internal
@YesNoCancelResult
fun askSaveWelcomeFile(file: VirtualFile, project: Project): Int {
  val result = MessageDialogBuilder.yesNoCancel(IdeBundle.message("welcome.file.dialog.title", file.name),
                                                IdeBundle.message("welcome.file.dialog.messages"))
    .yesText(IdeBundle.message("button.save")).noText(ApplicationBundle.message("settings.switch.project.button.dont.save")).show(project)
  WelcomeFilesUsageCollector.logCloseDialogClosed(project, result, 1)
  return result
}

/**
 * Asks the user to save the Home [files]. One file gets [askSaveWelcomeFile]. Several files get one dialog with their names.
 * Returns [Messages.OK] for "Save", [Messages.NO] for "Don't save", and [Messages.CANCEL] for "Cancel".
 */
@ApiStatus.Internal
@YesNoCancelResult
fun askSaveWelcomeFiles(files: List<VirtualFile>, project: Project): Int {
  files.singleOrNull()?.let { return askSaveWelcomeFile(it, project) }
  val result = MessageDialogBuilder.yesNoCancel(IdeBundle.message("welcome.files.dialog.title"),
                                                IdeBundle.message("welcome.files.dialog.messages",
                                                                  files.size.toString(),
                                                                  files.joinToString("<br>") { it.name }))
    .yesText(IdeBundle.message("button.save")).noText(ApplicationBundle.message("settings.switch.project.button.dont.save")).show(project)
  WelcomeFilesUsageCollector.logCloseDialogClosed(project, result, files.size)
  return result
}

/**
 * Copies the Home [files] to a target the user selects, then closes and deletes them.
 * One file gets the save dialog. Several files get a directory chooser and keep their names.
 * Each dialog starts in [startDirectory], or in the user home.
 * Returns false when the user cancels the dialog. Then nothing changes.
 * Returns false also when the write of a file fails. That file stays open, and the other files are closed and deleted.
 * [onSaved] gets the directory that holds the copies, when one file or more is written.
 */
@ApiStatus.Internal
fun saveWelcomeFilesOnClose(
  project: Project,
  files: List<VirtualFile>,
  startDirectory: Path? = null,
  onSaved: (directory: Path) -> Unit = {},
): Boolean {
  val file = files.singleOrNull()
  return if (file != null) {
    doSaveFileOnExit(project, file, startDirectory, onSaved)
  }
  else {
    doSaveFilesOnExit(project, files, startDirectory, onSaved)
  }
}

/**
 * Shows the save dialog and copies the Home [file] to the target. Then it opens the target and deletes [file].
 * The dialog starts in [startDirectory], or in the user home.
 * [openTarget] opens the target in place of an editor of [project]. A caller gives it when another project must show the target.
 * Returns false when the user cancels the dialog. Nothing is copied when [file] is deleted before the copy starts.
 * When the copy fails, [file] stays open and the target does not open.
 */
@ApiStatus.Internal
fun saveWelcomeFileAs(
  project: Project,
  file: VirtualFile,
  closeCurrentTab: Boolean,
  startDirectory: Path? = null,
  openTarget: ((VirtualFile) -> Unit)? = null,
): Boolean {
  val targetFile = showSaveFileDialog(project, file, startDirectory) ?: return false

  ApplicationManager.getApplication().invokeLater(
    {
      if (!file.isValid || writeWelcomeFiles(project, listOf(file)) { targetFile }.isEmpty()) {
        return@invokeLater
      }
      FileDocumentManager.getInstance().getCachedDocument(targetFile)?.let {
        PsiDocumentManager.getInstance(project).commitDocument(it)
      }

      ApplicationManager.getApplication().invokeLater(
        {
          val fileEditorManager = FileEditorManager.getInstance(project)

          if (closeCurrentTab) {
            closeAllEditors(fileEditorManager, file)
          }
          if (openTarget == null) fileEditorManager.openFile(targetFile) else openTarget(targetFile)

          IdeDocumentHistory.getInstance(project).includeCurrentPlaceAsChangePlace()

          deleteWelcomeFile(project, file)
        }, project.disposed)
    }, project.disposed)

  return true
}

private fun doSaveFileOnExit(project: Project, file: VirtualFile, startDirectory: Path?, onSaved: (directory: Path) -> Unit): Boolean {
  val targetFile = showSaveFileDialog(project, file, startDirectory) ?: return false

  if (writeWelcomeFiles(project, listOf(file)) { targetFile }.isEmpty()) {
    return false
  }
  targetFile.parent?.toNioPathOrNull()?.let(onSaved)

  deleteWelcomeFilesOnClose(project, listOf(file))

  return true
}

private fun showSaveFileDialog(project: Project, file: VirtualFile, startDirectory: Path?): VirtualFile? {
  val descriptor = FileSaverDescriptor(IdeBundle.message("dialog.title.save.as"), IdeBundle.message("label.choose.target.file"))
  file.extension?.let { descriptor.withExtensionFilter(it) }
  val dialog = FileChooserFactory.getInstance().createSaveFileDialog(descriptor, project)

  val fileWrapper = dialog.save(startDirectory ?: Path.of(SystemProperties.getUserHome()), file.name)

  return fileWrapper?.getVirtualFile(true) // DOTO: slowOps
}

private fun doSaveFilesOnExit(
  project: Project,
  files: List<VirtualFile>,
  startDirectory: Path?,
  onSaved: (directory: Path) -> Unit,
): Boolean {
  val start = startDirectory?.let { VfsUtil.findFile(it, true) } ?: VfsUtil.getUserHomeDir()
  val targetDir = FileChooserFactory.getInstance()
    .createFileChooser(FileChooserDescriptorFactory.singleDir(), project, null)
    .choose(project, start)
    .firstOrNull() ?: return false

  val written = writeWelcomeFiles(project, files) { createChildFile(targetDir, it) }
  if (written.isNotEmpty()) {
    targetDir.toNioPathOrNull()?.let(onSaved)
  }

  deleteWelcomeFilesOnClose(project, written)

  return written.size == files.size
}

/**
 * Writes each file of the Home [files] to the file that [target] gives for it. One write action holds all the writes.
 * A write that fails does not stop the next writes.
 * Returns the files that their targets hold now.
 * A failure with an exception goes to the log, and one error dialog names all such files.
 * A file whose target document stays unsaved gets no dialog here, see [writeFile].
 * The target document of a write that fails keeps no text of the Home file, so a later save of all documents does not write it.
 */
private fun writeWelcomeFiles(project: Project, files: List<VirtualFile>, target: (VirtualFile) -> VirtualFile): List<VirtualFile> {
  val written = ArrayList<VirtualFile>()
  val failed = ArrayList<VirtualFile>()
  ApplicationManager.getApplication().runWriteAction(Runnable {
    val manager = FileDocumentManager.getInstance()

    for (file in files) {
      try {
        if (writeFile(manager, file, target(file))) {
          written += file
        }
      }
      catch (e: Exception) {
        rethrowControlFlowException(e)
        LOG.warn("Cannot save the Home file ${file.path}", e)
        failed += file
      }
    }
  })

  if (failed.isNotEmpty()) {
    Messages.showErrorDialog(project,
                             IdeBundle.message("welcome.files.save.error.message", failed.joinToString("<br>") { it.name }),
                             UIBundle.message("cannot.save.files.dialog.title"))
  }
  return written
}

private fun createChildFile(targetDir: VirtualFile, file: VirtualFile): VirtualFile {
  val name = file.name
  val newFile = targetDir.findFile(name)
  if (newFile != null) {
    val ext = file.extension
    if (ext == null) {
      return createChildFile(targetDir, name, "")
    }
    return createChildFile(targetDir, file.nameWithoutExtension, ".${ext}")
  }
  return targetDir.createChildData(targetDir.fileSystem, name)
}

private fun createChildFile(targetDir: VirtualFile, name: String, extensionWithDot: String): VirtualFile {
  var index = 1
  while (true) {
    val newName = "${name}_${index++}${extensionWithDot}"
    val newFile = targetDir.findChild(newName)
    if (newFile == null) {
      return targetDir.createChildData(targetDir.fileSystem, newName)
    }
  }
}

/**
 * Writes the content of the Home [file] to [targetFile].
 * The text of the document of [file] goes to the document of [targetFile], and that document is saved.
 * Three cases copy the file on disk instead, see [copyFile]:
 * - [file] has no document.
 * - The document of [file] is a preview of a large file.
 * - [targetFile] has no writable document. A binary file format is an example.
 *
 * Returns false when the document of [targetFile] stays unsaved. For an I/O error of that save, the platform shows its own dialog.
 * After a save that fails, also with an exception, the document of [targetFile] gets back the text from before the write.
 * Throws an [IOException] when the copy on disk fails.
 */
@Throws(IOException::class)
private fun writeFile(manager: FileDocumentManager, file: VirtualFile, targetFile: VirtualFile): Boolean {
  val source = manager.getDocument(file)
  if (source == null || manager.isPartialPreviewOfALargeFile(source)) {
    // The copy needs no document of the target, so it does not load one.
    copyFile(manager, file, source, targetFile, manager.getCachedDocument(targetFile))
    return true
  }

  val target = manager.getDocument(targetFile)
  if (target == null || !target.isWritable) {
    copyFile(manager, file, source, targetFile, target)
  }
  else {
    targetFile.refresh(false, false)
    val wasUnsaved = manager.isDocumentUnsaved(target)
    val previousText = target.immutableCharSequence
    val previousStamp = target.modificationStamp
    var saved = false
    try {
      target.setText(source.charsSequence)
      manager.saveDocument(target)
      saved = !manager.isDocumentUnsaved(target)
    }
    finally {
      if (!saved) {
        restoreTarget(manager, targetFile, target, previousText, previousStamp, wasUnsaved)
      }
    }
    if (!saved) {
      return false
    }

    NonProjectFileWritingAccessProvider.allowWriting(listOf(targetFile))

    val locatedProject = TrustedProjectsLocator.locateProject(targetFile.fileSystem.getNioPath(targetFile) ?: return true, null)
    TrustedProjects.setProjectTrusted(locatedProject, true)
  }
  return true
}

/**
 * Puts [text] and [stamp] back into [target], the document of [targetFile], after a save of [target] that failed.
 * With [wasUnsaved], the document stays unsaved, as it was before the save. Without it, the document has no unsaved text again.
 * A failure goes to the log, so the exception of the save stays the one that the caller gets.
 */
private fun restoreTarget(
  manager: FileDocumentManager,
  targetFile: VirtualFile,
  target: Document,
  text: CharSequence,
  stamp: Long,
  wasUnsaved: Boolean,
) {
  try {
    CommandProcessor.getInstance().executeCommand(null, { (target as DocumentEx).replaceText(text, stamp) }, "", null)
    if (!wasUnsaved) {
      // The text and the stamp equal the file again, so the save writes nothing.
      manager.saveDocument(target)
    }
  }
  catch (e: Exception) {
    rethrowControlFlowException(e)
    LOG.warn("Cannot put back the text of the document of ${targetFile.path}", e)
  }
}

/**
 * Copies the Home [file] on disk to [targetFile].
 * [source] is the document of [file], and [target] is the document of [targetFile]. Each is `null` when the file has none.
 * The unsaved text of [source] goes to disk first. The unsaved text of [target] is lost: the user replaces that file.
 */
@Throws(IOException::class)
private fun copyFile(manager: FileDocumentManager, file: VirtualFile, source: Document?, targetFile: VirtualFile, target: Document?) {
  if (source != null) {
    manager.saveDocument(source)
    if (manager.isDocumentUnsaved(source)) {
      throw IOException("Cannot write the text of ${file.path} to disk before its copy to ${targetFile.path}")
    }
  }
  FileUtil.copy(file.toNioPath().toFile(), targetFile.toNioPath().toFile())
  // The copy does not go through the VFS.
  VfsUtil.markDirtyAndRefresh(false, false, false, targetFile)
  // The refresh reloads only a document with no unsaved text.
  if (target != null && manager.isDocumentUnsaved(target)) {
    manager.reloadFromDisk(target)
  }
}

/**
 * Closes every editor of [file] in every window, and in the editors of a remote client.
 */
private fun closeAllEditors(fileEditorManager: FileEditorManager, file: VirtualFile) {
  if (fileEditorManager is FileEditorManagerImpl) {
    fileEditorManager.closeBlocking(EditorCloseRequest.File(file, EditorClosePurpose.PROGRAM, moveFocus = true))
  }
  else {
    fileEditorManager.closeFile(file)
  }
}

/**
 * The count of the editor tabs of this file in [project], over each editor area, also of a detached window.
 * An editor manager with no windows has one tab for an open file.
 */
@ApiStatus.Internal
fun VirtualFile.editorTabCount(project: Project): Int {
  val manager = FileEditorManager.getInstance(project)
  return if (manager is FileEditorManagerImpl) manager.getAllComposites(this).size else if (manager.isFileOpen(this)) 1 else 0
}

/**
 * Deletes the Home [file] without a confirmation.
 */
@ApiStatus.Internal
fun deleteWelcomeFile(project: Project, file: VirtualFile) {
  if (file.isValid()) {
    val psiFile = PsiManager.getInstance(project).findFile(file)
    if (psiFile != null) {
      UndoUtil.disableUndoFor(file)
      DeleteHandler.deletePsiElement(arrayOf(psiFile), project, false)
    }
  }
}

/**
 * Closes the editors of the Home [files] and deletes the files without a confirmation.
 */
@ApiStatus.Internal
fun deleteWelcomeFilesOnClose(project: Project, files: List<VirtualFile>) {
  val psiManager = PsiManager.getInstance(project)
  val fileEditorManager = FileEditorManager.getInstance(project)
  val toDelete = mutableListOf<PsiElement>()

  for (file in files) {
    closeAllEditors(fileEditorManager, file)

    if (file.isValid()) {
      val psiFile = psiManager.findFile(file)
      if (psiFile != null) {
        toDelete.add(psiFile)
      }
    }
  }

  DeleteHandler.deletePsiElement(toDelete.toArray(PsiElement.EMPTY_ARRAY), project, false)
}