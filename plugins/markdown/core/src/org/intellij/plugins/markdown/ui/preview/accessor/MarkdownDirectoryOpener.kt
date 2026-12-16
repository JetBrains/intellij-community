// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.ui.preview.accessor

import com.intellij.ide.actions.RevealFileAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.toNioPathOrNull
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.psi.PsiManager
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.intellij.util.system.LowLevelLocalMachineAccess
import org.jetbrains.annotations.ApiStatus

/**
 * Opens [directory] in the system file manager.
 *
 * On macOS, Finder only selects [directory] in its parent directory, and nothing starts.
 * To open [directory] itself can start an application, because an application bundle is a directory.
 */
// The system file manager runs on the local machine, so the local OS is the right one.
@OptIn(LowLevelLocalMachineAccess::class)
@ApiStatus.Internal
fun openDirectoryInFileManager(directory: VirtualFile) {
  if (!directory.isValid || !directory.isDirectory) {
    return
  }
  val path = directory.toNioPathOrNull() ?: return
  RevealFileAction.openDirectory(path)
}

/**
 * Tells whether a link to [directory] opens the system file manager.
 *
 * The Project view shows a folder in the project content and a remote folder.
 * The file manager shows each other local folder, also an excluded folder and a library folder.
 * A remote backend opens no file manager, because the user does not see its machine.
 */
@ApiStatus.Internal
@RequiresReadLock
fun shouldOpenInFileManager(project: Project, directory: VirtualFile): Boolean {
  if (IdeProductMode.isBackend || !directory.isInLocalFileSystem) {
    return false
  }
  val psiManager = PsiManager.getInstance(project)
  // An excluded folder has no PSI.
  val psiDirectory = psiManager.findDirectory(directory) ?: return true
  return !psiManager.isInProject(psiDirectory)
}
