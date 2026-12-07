// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.performancePlugin.commands

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.annotations.ApiStatus

/**
 * Gives the Project View commands access to the split Project View.
 *
 * The optional module `intellij.performanceTesting.projectView` implements it.
 * So the commands do not depend on the split Project View, and the plugin loads in a product without it, such as Gateway.
 * Such a product has no implementation, and [getInstance] fails there.
 */
@ApiStatus.Internal
interface SplitProjectViewSupport {
  companion object {
    private val EP_NAME: ExtensionPointName<SplitProjectViewSupport> =
      ExtensionPointName("com.jetbrains.performancePlugin.splitProjectViewSupport")

    fun getInstance(): SplitProjectViewSupport {
      return EP_NAME.extensionList.firstOrNull() ?: error("The split Project View support is not loaded")
    }
  }

  /**
   * Finds the file at the [relativePath] in the base directories of the project on the backend.
   */
  suspend fun findFile(project: Project, relativePath: String): VirtualFile?

  /**
   * Selects the [file] in the current Project View pane with Select In, and waits for the selection.
   */
  suspend fun selectIn(project: Project, file: VirtualFile)

  /**
   * Waits until the tool window of the split Project View has a current pane.
   */
  suspend fun awaitInitialization(project: Project)

  /**
   * Tells if the [node] of the split Project View tree is a directory whose main text ends with the [name].
   * The main text of a compacted node holds the names of several directories, so it can end with the [name].
   */
  fun isDirectoryNode(node: Any?, name: String): Boolean
}
