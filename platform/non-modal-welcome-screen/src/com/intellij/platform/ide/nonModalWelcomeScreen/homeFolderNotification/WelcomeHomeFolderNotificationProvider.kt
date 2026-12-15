// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.nonModalWelcomeScreen.homeFolderNotification

import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.RefreshQueue
import com.intellij.openapi.wm.ex.WelcomeScreenProjectProvider
import com.intellij.platform.ide.nonModalWelcomeScreen.NonModalWelcomeScreenBundle
import com.intellij.platform.ide.nonModalWelcomeScreen.isWelcomeExperienceProjectSync
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.util.PsiUtilCore
import com.intellij.refactoring.move.MoveCallback
import com.intellij.refactoring.move.moveFilesOrDirectories.MoveFilesOrDirectoriesUtil
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.EditorNotificationProvider
import com.intellij.ui.EditorNotifications
import com.intellij.util.SystemProperties
import com.intellij.util.concurrency.AppExecutorUtil
import org.jetbrains.annotations.Nls
import java.util.function.Function
import javax.swing.JComponent

/**
 * Shows a notification banner in the welcome project for a file that the open of the welcome project removes.
 * Such a file is in the welcome project directory, see [WelcomeScreenProjectProvider.isRemovedOnOpen].
 * The banner action moves all such entries of that directory with the "Move" refactoring dialog.
 */
internal class WelcomeHomeFolderNotificationProvider : EditorNotificationProvider, DumbAware {
  override fun collectNotificationData(project: Project, file: VirtualFile): Function<FileEditor, JComponent?>? {
    if (!project.isWelcomeExperienceProjectSync()) {
      return null
    }
    val home = findEntryRemovedOnOpen(file)?.parent ?: return null
    return Function { fileEditor -> createNotificationPanel(project, fileEditor, file, home) }
  }

  private fun createNotificationPanel(project: Project, fileEditor: FileEditor, file: VirtualFile, home: VirtualFile): EditorNotificationPanel {
    val panel = object : EditorNotificationPanel(fileEditor, EditorNotificationPanel.Status.Warning) {
      init {
        myTextLabel.setAllowAutoWrapping(true)
      }
    }
    panel.text = NonModalWelcomeScreenBundle.message("welcome.screen.notification.home.folder.text")
    panel.createActionLabel(NonModalWelcomeScreenBundle.message("welcome.screen.notification.home.folder.move.all.button")) {
      moveEntriesRemovedOnOpen(project, file, home)
    }
    return panel
  }
}

/**
 * Returns the entry that the welcome project removes from Home when it opens.
 * Checks the opened path of [file] before its canonical path. Returns the entry under the canonical Home directory.
 */
internal fun findEntryRemovedOnOpen(file: VirtualFile): VirtualFile? {
  if (!file.isValid || !file.isInLocalFileSystem) {
    return null
  }
  val homePath = WelcomeScreenProjectProvider.getWelcomeScreenProjectPath() ?: return null
  val configuredHome = LocalFileSystem.getInstance().findFileByNioFile(homePath) ?: return null
  val home = configuredHome.canonicalFile ?: return null

  findEntryRemovedOnOpen(home, file)?.let { return it }
  if (configuredHome != home) {
    findEntryRemovedOnOpen(configuredHome, file)?.let { return home.findChild(it.name) }
  }
  return file.canonicalFile?.let { findEntryRemovedOnOpen(home, it) }
}

private fun findEntryRemovedOnOpen(home: VirtualFile, file: VirtualFile): VirtualFile? {
  val entry = generateSequence(file) { it.parent }.firstOrNull { it.parent == home } ?: return null
  return entry.takeIf { WelcomeScreenProjectProvider.isRemovedOnOpen(it.toNioPath()) }
}

/**
 * Opens the "Move" dialog for the entries of [home] that the open of the welcome project removes.
 * Before the move dialog, a warning lists each entry without PSI. Such an entry stays in [home].
 * Uses the user's home directory as the initial move destination when available.
 */
internal fun moveEntriesRemovedOnOpen(
  project: Project,
  file: VirtualFile,
  home: VirtualFile,
  findPsi: (VirtualFile) -> PsiFileSystemItem? = { PsiUtilCore.findFileSystemItem(project, it) },
  showWarning: (@Nls String) -> Unit = {
    Messages.showWarningDialog(project, it, NonModalWelcomeScreenBundle.message("welcome.screen.notification.home.folder.not.moved.title"))
  },
  showMove: (List<PsiFileSystemItem>, PsiDirectory?) -> Unit = { elements, target -> showMoveDialog(project, elements, target) },
) {
  if (project.isDisposed || !home.isValid || !file.isValid) {
    return
  }
  val modality = ModalityState.current()
  val executor = AppExecutorUtil.getAppExecutorService()
  val prepareMove = ReadAction.nonBlocking<MoveRequest?> {
    if (project.isDisposed || findEntryRemovedOnOpen(file)?.parent != home) {
      return@nonBlocking null
    }
    val userHome = StandardFileSystems.local().findFileByPath(FileUtil.toSystemIndependentName(SystemProperties.getUserHome()))
    val initialTarget = (userHome?.let(findPsi) as? PsiDirectory)?.takeIf { it.isValid }
    val entries = home.children
      .filter { it.isValid && it.parent == home && WelcomeScreenProjectProvider.isRemovedOnOpen(it.toNioPath()) }
      .associateWith { entry -> findPsi(entry)?.takeIf { it.isValid && it.virtualFile == entry } }
    val warningNames = getEntriesForMoveWarning(entries).map { it.name }
    val warning = warningNames.takeIf { it.isNotEmpty() }?.let(::formatMoveWarning)
    MoveRequest(entries.values.filterNotNull(), warning, initialTarget)
  }.expireWith(project)
    .expireWhen { !home.isValid || !file.isValid }
    .coalesceBy(WelcomeHomeFolderNotificationProvider::class.java, project, home)
    .finishOnUiThread(modality) { request ->
      if (request == null || project.isDisposed || !home.isValid) {
        return@finishOnUiThread
      }
      request.warning?.let(showWarning)
      if (project.isDisposed || !home.isValid) {
        return@finishOnUiThread
      }
      val elements = runReadActionBlocking {
        request.elements.filter { it.isValid && it.virtualFile.parent == home }
      }
      if (elements.isNotEmpty()) {
        showMove(elements, request.initialTarget?.takeIf { it.isValid })
      }
    }

  executor.execute {
    val loaded = runReadActionBlocking {
      if (project.isDisposed || !home.isValid || !file.isValid) {
        return@runReadActionBlocking false
      }
      // Load the children so the refresh scans the full directory.
      home.getChildren()
      true
    }
    if (!loaded) {
      return@execute
    }
    RefreshQueue.getInstance().refresh(false, false, null, modality, home)
    prepareMove.submit(executor)
  }
}

private class MoveRequest(
  val elements: List<PsiFileSystemItem>,
  val warning: @Nls String?,
  val initialTarget: PsiDirectory?,
)

internal fun getEntriesForMoveWarning(entries: Map<VirtualFile, PsiFileSystemItem?>): Set<VirtualFile> {
  return entries.filterValues { it == null }.keys
}

private fun formatMoveWarning(names: Collection<String>): @Nls String {
  return NonModalWelcomeScreenBundle.message(
    "welcome.screen.notification.home.folder.not.moved.message",
    names.joinToString("<br>") { StringUtil.escapeXmlEntities(it) },
  )
}

private fun showMoveDialog(project: Project, elements: List<PsiFileSystemItem>, initialTarget: PsiDirectory?) {
  val callback = MoveCallback { EditorNotifications.getInstance(project).updateAllNotifications() }
  MoveFilesOrDirectoriesUtil.doMove(project, elements.toTypedArray(), arrayOf<PsiElement?>(initialTarget), callback)
}
