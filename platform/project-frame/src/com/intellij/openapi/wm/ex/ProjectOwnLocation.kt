// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.ex

import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.annotations.ApiStatus.Experimental
import org.jetbrains.annotations.ApiStatus.Internal

/**
 * Tells whether the UI must not show or offer the directory of [project], see [ProjectFrameCapability.SUPPRESS_OWN_LOCATION].
 * `false` for no project, for the default project and for a disposed project.
 */
@Internal
@Experimental
fun isOwnLocationSuppressed(project: Project?): Boolean {
  if (project == null || project.isDefault || project.isDisposed) {
    return false
  }
  return service<ProjectFrameCapabilitiesService>().has(project, ProjectFrameCapability.SUPPRESS_OWN_LOCATION)
}

/**
 * The directory of [project] that the UI can show or offer to the user: [guessProjectDir], but never the own directory of
 * a project with [ProjectFrameCapability.SUPPRESS_OWN_LOCATION]. A base directory of such a project that is another
 * directory stays a location for the user.
 */
@Internal
@Experimental
fun guessProjectDirForUser(project: Project): VirtualFile? {
  if (project.isDefault || project.isDisposed) {
    return null
  }
  val directory = project.guessProjectDir() ?: return null
  val basePath = project.basePath
  // The file system decides whether two paths name one directory: the letter case of the base path can differ from the file.
  val isOwnDirectory = basePath != null && VfsUtilCore.pathEqualsTo(directory, basePath)
  return if (isOwnDirectory && isOwnLocationSuppressed(project)) null else directory
}
