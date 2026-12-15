// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.terminal

// @spec community/plugins/terminal/openspec/specs/start-directory/spec.md

import com.intellij.diagnostic.PluginException
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.util.io.NioFiles
import com.intellij.openapi.vfs.toNioPathOrNull
import com.intellij.platform.eel.provider.getRemoteProjectBaseNioPath
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresReadLockAbsence
import org.jetbrains.plugins.terminal.startup.TerminalWorkingDirectoryCustomizer
import java.nio.file.Path

private val LOG = logger<TerminalWorkingDirectoryCustomizer>()

/**
 * The default value of the Start directory of [project]: the first `TerminalWorkingDirectoryCustomizer`, else the
 * deprecated [LocalTerminalCustomizer], else the project folder. `null` when none of them gives a directory.
 */
@RequiresBackgroundThread
@RequiresReadLockAbsence
internal fun findProjectDefaultStartingDirectory(project: Project): Path? {
  return callWorkingDirectoryCustomizers(project)
         ?: callDeprecatedWorkingDirectoryCustomizers(project)
         ?: getProjectFolder(project)
}

private fun callWorkingDirectoryCustomizers(project: Project): Path? {
  for (customizer in TerminalWorkingDirectoryCustomizer.EP_NAME.extensionList) {
    try {
      val directory = customizer.getDefaultStartWorkingDirectory(project)
      if (directory != null) {
        return directory
      }
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      LOG.error(PluginException.createByClass("Exception during getting start directory by ${customizer::class.java}", e, customizer::class.java))
    }
  }
  return null
}

private fun callDeprecatedWorkingDirectoryCustomizers(project: Project): Path? {
  @Suppress("DEPRECATION")
  for (customizer in LocalTerminalCustomizer.EP_NAME.extensionList) {
    try {
      val directory = customizer.getDefaultFolder(project)
      if (directory != null) {
        return NioFiles.toPath(directory)
      }
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      LOG.error("Exception during getting default folder", e)
    }
  }
  return null
}

private fun getProjectFolder(project: Project): Path? {
  return if (ApplicationManager.getApplication().isUnitTestMode) {
    // Use just `guessProjectDir` in unit tests because in this case it is "temp:///src"
    // and `EelPath.parse` call in `getRemoteProjectBaseNioPath` will fail for this path on Windows.
    project.guessProjectDir()?.toNioPathOrNull()
  }
  else {
    // Can't just use `guessProjectDir` because in RD case it would return a path to the fake thin client project.
    // While we need a true "MultiRoutingFileSystem" path that points to the remote project path.
    project.getRemoteProjectBaseNioPath()
  }
}
