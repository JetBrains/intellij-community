// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.recentFiles.shared

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.concurrency.annotations.RequiresReadLock
import org.jetbrains.annotations.ApiStatus

/**
 * Supplies the path text of a recent file.
 *
 * The recent files model builds every other field itself, so it works without a contributor. The contributor of the
 * backend module needs the file name index, so it answers only in a process with a backend. A product can register a
 * contributor that needs no index, as JetBrains Light does.
 */
@ApiStatus.Internal
interface RecentFilePresentationContributor {
  /**
   * Returns the text that tells where [file] is, or null when this contributor has no text for [file].
   */
  @RequiresReadLock(generateAssertion = false /* IJPL-115548 */)
  fun getPathText(project: Project, file: VirtualFile): String?

  companion object {
    internal val EP_NAME: ExtensionPointName<RecentFilePresentationContributor> =
      ExtensionPointName("com.intellij.recentFiles.presentationContributor")
  }
}
