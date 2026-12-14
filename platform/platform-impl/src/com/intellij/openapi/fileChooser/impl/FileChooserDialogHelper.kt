// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileChooser.impl

import com.intellij.core.CoreFileTypeRegistry
import com.intellij.ide.IdeBundle
import com.intellij.ide.highlighter.ArchiveFileType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.impl.LaterInvocator
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.fileChooser.PathValidationException
import com.intellij.openapi.fileTypes.FileTypeRegistry
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.impl.jar.CoreJarFileSystem
import com.intellij.openapi.vfs.local.CoreLocalFileSystem
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.ui.UIBundle
import com.intellij.util.ThrowableConsumer
import com.intellij.util.UriUtil
import com.intellij.util.system.LowLevelLocalMachineAccess
import com.intellij.util.system.OS
import com.jetbrains.JBRFileDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Component
import java.awt.FileDialog
import java.awt.KeyboardFocusManager
import java.nio.file.FileSystems
import java.nio.file.Path

private val LOG = logger<FileChooserDialogHelper>()

@OptIn(LowLevelLocalMachineAccess::class)
internal class FileChooserDialogHelper(private val descriptor: FileChooserDescriptor) : Disposable {
  @Suppress("SpellCheckingInspection")
  private val ZIP_FS_TYPE = "zipfs"

  private val localFs by lazy {
    ApplicationManager.getApplication()?.let { StandardFileSystems.local() } ?: CoreLocalFileSystem()
  }
  private val jarFs by lazy {
    ApplicationManager.getApplication()?.let { StandardFileSystems.jar() } ?: CoreJarFileSystem()
  }

  init {
    if (!FileTypeRegistry.isInstanceSupplierSet()) {
      val registry = CoreFileTypeRegistry()
      registry.registerFileType(ArchiveFileType.INSTANCE, "zip")
      registry.registerFileType(ArchiveFileType.INSTANCE, "jar")
      FileTypeRegistry.setInstanceSupplier( { registry }, this)
    }
  }

  override fun dispose() { }

  fun setNativeDialogProperties() {
    if (OS.CURRENT == OS.Windows) {
      System.setProperty("sun.awt.windows.useCommonItemDialog", "true")
    }
  }

  fun setFileFilter(fileDialog: JBRFileDialog, descriptor: FileChooserDescriptor) {
    val extFilter = descriptor.extensionFilter
    if (extFilter != null) {
      val fileTypes = extFilter.second.toTypedArray()
      if (OS.CURRENT == OS.macOS) {
        // `NSOpenPanel` doesn't recognize complex extensions (like e.g. "gradle.kts")
        for (i in fileTypes.indices) {
          val p = fileTypes[i]!!.lastIndexOf('.')
          if (p >= 0) {
            fileTypes[i] = fileTypes[i]!!.substring(p + 1)
          }
        }
      }
      fileDialog.setFileFilterExtensions(extFilter.first, fileTypes)
    }
  }

  fun showNativeDialog(fileDialog: FileDialog) {
    val app = ApplicationManager.getApplication()
    if (app != null) {
      LaterInvocator.enterModal(fileDialog)
    }
    val previousFocusOwner = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
    try {
      fileDialog.isVisible = true
    }
    finally {
      if (app != null) {
        LaterInvocator.leaveModal(fileDialog)
      }
      previousFocusOwner?.requestFocus()
      Disposer.dispose(this)
    }
  }

  fun selectedFiles(paths: List<Path>, parent: Component?, title: @NlsContexts.DialogTitle String): Array<VirtualFile> {
    val owner = if (parent != null) ModalTaskOwner.component(parent) else ModalTaskOwner.guess()
    val [results, misses, rejected] = runWithModalProgressBlocking(owner, UIBundle.message("file.chooser.vfs.progress")) {
      val results = mutableListOf<VirtualFile>()
      val misses = mutableListOf<@NlsSafe String>()
      val rejected = mutableListOf<VirtualFile>()
      for (path in paths) {
        val file = toVirtualFile(path)
        if (file == null || !file.isValid()) {
          misses += path.toUri().toString()
        }
        else {
          val adjusted = descriptor.getFileToSelect(file)
          if (adjusted != null) {
            results += adjusted
          }
          else {
            rejected += file
          }
        }
      }
      Triple(results, misses, rejected)
    }

    if (misses.isNotEmpty()) {
      val urls = misses.joinToString("<br>") { "&nbsp;&nbsp;&nbsp;${it}" }
      val message = UIBundle.message("file.chooser.vfs.lookup", urls)
      Messages.showErrorDialog(parent, message, title)
      return emptyArray()
    }

    if (rejected.isNotEmpty()) {
      val urls = rejected.joinToString("<br>") { "&nbsp;&nbsp;&nbsp;${it}" }
      val message = UIBundle.message("file.chooser.vfs.reject", urls)
      Messages.showErrorDialog(parent, message, title)
      return emptyArray()
    }

    if (results.isEmpty()) return emptyArray()

    try {
      val selectedFiles = VfsUtilCore.toVirtualFileArray(results)
      descriptor.validateSelectedFiles(selectedFiles)
      return selectedFiles
    }
    catch (e: Exception) {
      if (!descriptor.isValidationErrorShown(e)) throw e
      Messages.showErrorDialog(parent, e.message, title)
      return emptyArray()
    }
  }

  private fun toVirtualFile(path: Path): VirtualFile? =
    if (path.fileSystem == FileSystems.getDefault()) {
      localFs.refreshAndFindFileByPath(path.toString())
    }
    else try {
      val store = path.fileSystem.fileStores.iterator().next()
      if (store.type() == ZIP_FS_TYPE) {
        val localPath = UriUtil.trimTrailingSlashes(store.name())
        jarFs.refreshAndFindFileByPath(UriUtil.trimTrailingSlashes(localPath) + '!' + path)
      }
      else null
    }
    catch (e: Exception) {
      thisLogger().warn(e)
      null
    }

  companion object {
    /**
     * Calls [validator] for [paths] on a background thread and shows a modal progress.
     * When [validator] throws [PathValidationException], shows its message and returns `false`.
     */
    @JvmStatic
    fun validatePaths(
      paths: List<Path>,
      validator: ThrowableConsumer<List<Path>, Exception>,
      parent: Component?,
      title: @NlsContexts.DialogTitle String,
    ): Boolean {
      val owner = if (parent != null) ModalTaskOwner.component(parent) else ModalTaskOwner.guess()
      try {
        runWithModalProgressBlocking(owner, IdeBundle.message("universal.file.chooser.progress.validating.files")) {
          withContext(Dispatchers.IO) { validator.consume(paths) }
        }
        return true
      }
      catch (e: PathValidationException) {
        LOG.debug("the validator rejected $paths: ${e.message}")
        Messages.showErrorDialog(parent, e.message, title)
        return false
      }
    }
  }
}
