// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileChooser

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.ide.IdeBundle
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileChooser.impl.FileChooserDialogHelper
import com.intellij.openapi.fileChooser.impl.FileChooserUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.ui.UIBundle
import com.intellij.util.ThrowableConsumer
import com.intellij.util.ui.OwnerOptional
import com.jetbrains.JBRFileDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import java.awt.Component
import java.awt.FileDialog
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

private val LOG = logger<NativeNioFileChooserDialog>()

/**
 * A native file chooser dialogue that gives the chosen files as [Path] values.
 *
 * This is a replica of `NativeFileChooserDialogImpl` that does not use the VFS.
 * The dialogue shows only the local file system, so it ignores paths from other file systems.
 */
@ApiStatus.Internal
class NativeNioFileChooserDialog(
  private val descriptor: FileChooserDescriptor,
  parent: Component?,
  private val project: Project?,
) : NioFileChooserDialog {
  private val parent: Component? = parent ?: IdeFocusManager.getInstance(project).focusOwner
  private val helper = FileChooserDialogHelper(descriptor)
  private val title: @NlsContexts.DialogTitle String = descriptor.title ?: UIBundle.message("file.chooser.default.title")
  private val fileDialog: FileDialog
  private var pathValidator: ThrowableConsumer<List<Path>, Exception>? = null

  init {
    helper.setNativeDialogProperties()

    fileDialog = OwnerOptional.create(
      parent,
      { owner -> FileDialog(owner, title, FileDialog.LOAD) },
      { owner -> FileDialog(owner, title, FileDialog.LOAD) })

    val jbrDialog = JBRFileDialog.get(fileDialog)
    if (jbrDialog != null) {
      var hints = jbrDialog.hints
      if (descriptor.isChooseFolders) hints = hints or JBRFileDialog.SELECT_DIRECTORIES_HINT
      if (descriptor.isChooseFiles || descriptor.isChooseJarContents) hints = hints or JBRFileDialog.SELECT_FILES_HINT
      jbrDialog.hints = hints
      jbrDialog.setLocalizationString(JBRFileDialog.OPEN_FILE_BUTTON_KEY, IdeBundle.message("windows.native.common.dialog.open"))
      jbrDialog.setLocalizationString(JBRFileDialog.OPEN_DIRECTORY_BUTTON_KEY, IdeBundle.message("windows.native.common.dialog.select.folder"))
      jbrDialog.setLocalizationString(JBRFileDialog.ALL_FILES_COMBO_KEY, IdeBundle.message("windows.native.common.dialog.all"))
      helper.setFileFilter(jbrDialog, descriptor)
    }
  }

  override fun choose(vararg toSelect: Path, preferLastOverToSelect: Boolean): List<Path> {
    val explicit = toSelect.firstOrNull()
    val target = if (preferLastOverToSelect) lastOpenedPath() ?: explicit else explicit
    target?.let { preselect(it) }

    fileDialog.isMultipleMode = descriptor.isChooseMultiple

    helper.showNativeDialog(fileDialog)

    val selectedFiles = fileDialog.files
    if (selectedFiles.isEmpty()) return emptyList()

    @Suppress("IO_FILE_USAGE")
    val selectedPaths = selectedFiles.map { it.toPath() }
    if (!validateSelectedPaths(selectedPaths)) return emptyList()

    FileChooserUtil.setLastOpenedFile(project, selectedPaths.first())
    return selectedPaths
  }

  override fun setPathValidator(validator: ThrowableConsumer<List<Path>, Exception>?) {
    pathValidator = validator
  }

  /**
   * Sets the directory and the file that the dialogue shows when it opens.
   * The dialogue can show only local paths, so this method ignores the other paths.
   */
  private fun preselect(path: Path) {
    if (path.fileSystem != FileSystems.getDefault()) return
    val parentPath = path.parent ?: return
    if (Files.isDirectory(path)) {
      fileDialog.directory = path.toString()
      fileDialog.file = null
    }
    else {
      fileDialog.directory = parentPath.toString()
      fileDialog.file = path.toString()
    }
  }

  private fun lastOpenedPath(): Path? {
    val last = FileChooserUtil.getLastOpenedFilePath(project) ?: return null
    return try {
      Path.of(last)
    }
    catch (e: InvalidPathException) {
      LOG.debug(e) { "NativeNioFileChooserDialog.lastOpenedPath: the path '$last' is not valid" }
      null
    }
  }

  /**
   * Checks [paths] with [pathValidator]. The validation can do I/O, so it runs on [Dispatchers.IO]
   * and shows a modal progress when it takes long.
   * When the validation fails, shows an error dialogue and returns false.
   * A [PathValidationException] is an expected rejection. Other exceptions are logged as unexpected.
   */
  private fun validateSelectedPaths(paths: List<Path>): Boolean {
    val validator = pathValidator ?: return true
    val owner = parent?.let { ModalTaskOwner.component(it) } ?: ModalTaskOwner.guess()
    try {
      runWithModalProgressBlocking(owner, IdeBundle.message("universal.file.chooser.progress.validating.files")) {
        withContext(Dispatchers.IO) { validator.consume(paths) }
      }
      return true
    }
    catch (e: PathValidationException) {
      LOG.debug { "NativeNioFileChooserDialog.validateSelectedPaths: the validator rejected $paths: ${e.message}" }
      Messages.showErrorDialog(parent, e.message, title)
      return false
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      LOG.warn("NativeNioFileChooserDialog.validateSelectedPaths: the validation of $paths failed unexpectedly", e)
      Messages.showErrorDialog(parent, e.message, title)
      return false
    }
  }
}
