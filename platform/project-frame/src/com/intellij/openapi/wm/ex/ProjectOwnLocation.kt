// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.ex

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.annotations.ApiStatus.Experimental
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.SystemIndependent
import java.util.concurrent.CancellationException

/**
 * Names the project directories that are internal to the product.
 *
 * The user did not choose such a directory, so the UI shows no path of it. The frame title, the project widget and the list
 * of the project windows show only the name of an open project there. The row of a recent project there shows the given
 * name and no path. The directory is no location for the user either: a file chooser does not start in it, and a macro of
 * the project directory has no value.
 *
 * See [isOwnLocationSuppressed], [guessProjectDirForUser] and [nameOfProjectWithNoLocation].
 */
@Internal
@Experimental
interface ProjectOwnLocationSuppressor {
  /**
   * Returns the name to show for the project at [projectPath] when its directory is internal to the product, or `null` for
   * each other directory. [projectPath] is the base path of an open project, or the path of a recent project.
   *
   * The platform calls this on any thread, also in an action update. So the answer must be fast.
   */
  fun nameOfProjectWithNoLocation(projectPath: @SystemIndependent String): @NlsSafe String?

  companion object {
    @JvmField
    val EP_NAME: ExtensionPointName<ProjectOwnLocationSuppressor> = ExtensionPointName("com.intellij.projectOwnLocationSuppressor")
  }
}

/**
 * The name to show for the project at [projectPath] when its directory is internal to the product, or `null` for each other
 * directory, see [ProjectOwnLocationSuppressor]. The first extension with an answer gives the name.
 */
@Internal
@Experimental
fun nameOfProjectWithNoLocation(projectPath: @SystemIndependent String): @NlsSafe String? {
  for (suppressor in ProjectOwnLocationSuppressor.EP_NAME.extensionsIfPointIsRegistered) {
    try {
      suppressor.nameOfProjectWithNoLocation(projectPath)?.let { return it }
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (e: Throwable) {
      logger<ProjectOwnLocationSuppressor>().error(e)
    }
  }
  return null
}

/**
 * Tells whether the UI must not show or offer the directory of [project], see [ProjectOwnLocationSuppressor].
 * `false` for no project, for the default project, for a disposed project and for a project with no base path.
 */
@Internal
@Experimental
fun isOwnLocationSuppressed(project: Project?): Boolean {
  if (project == null || project.isDefault || project.isDisposed) {
    return false
  }
  val basePath = project.basePath ?: return false
  return nameOfProjectWithNoLocation(basePath) != null
}

/**
 * The directory of [project] that the UI can show or offer to the user: [guessProjectDir], but never the own directory of
 * a project with no location for the user, see [isOwnLocationSuppressed]. A base directory of such a project that is another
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
