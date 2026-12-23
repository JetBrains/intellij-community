// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.util.text.StringUtil
import com.intellij.python.community.execService.Args
import com.intellij.python.community.execService.BinaryToExec
import com.intellij.python.community.execService.ExecService
import com.intellij.python.community.execService.python.PyHelper
import com.intellij.python.community.execService.python.executeHelper
import com.jetbrains.python.PyBundle
import com.jetbrains.python.Result
import com.jetbrains.python.errorProcessing.PyResult
import java.nio.file.Path

/**
 * What the helper prefixes to the one line saying why it could not put the bin directory of the tool it just
 * installed on PATH. Kept in step with `PATH_NOT_UPDATED_MARKER` in `pycharm_package_installer.py`.
 */
private const val PATH_NOT_UPDATED_MARKER = "PYCHARM-PATH-NOT-UPDATED: "

/**
 * Installs an executable via a Python helper.
 *
 * @param [pythonExecutable] The path to the Python executable (could be "py" or "python").
 *
 * @return executable [Path]
 */
internal suspend fun installExecutableViaPythonScript(pythonExecutable: BinaryToExec, vararg args: String): PyResult<Path> {
  val output = parseInstallerOutput(
    ExecService().executeHelper(pythonExecutable, PyHelper("pycharm_package_installer.py"), Args(*args)).getOr { return it }
  )
  // The tool is installed, so a PATH that the helper could not change is no failure. But the tool then does not run in
  // a terminal, so the user is told, and not only the log (PY-95112).
  output.pathNotUpdatedReason?.let { reason ->
    LOG.warn("pycharm_package_installer.py left PATH alone: $reason")
    notifyPathNotUpdated(output.executable, reason)
  }
  return Result.success(Path.of(output.executable))
}

/** What `pycharm_package_installer.py` printed: the path of the installed [executable], and why PATH stayed as it was. */
internal data class InstallerOutput(val executable: String, val pathNotUpdatedReason: String?)

/** Reads the output of `pycharm_package_installer.py`: its last line is the path of the executable. */
internal fun parseInstallerOutput(output: String): InstallerOutput =
  InstallerOutput(
    executable = output.trimEnd().lines().last().trim(),
    pathNotUpdatedReason = output.lineSequence().firstOrNull { it.startsWith(PATH_NOT_UPDATED_MARKER) }
      ?.removePrefix(PATH_NOT_UPDATED_MARKER)?.trim(),
  )

/**
 * A sticky warning that the folder of [executable] is not on PATH. The callers install for a machine and have no
 * project, so the IDE shows it in the active window and keeps it in the Notifications tool window. A balloon under the
 * modal Settings dialog is easy to miss. The paths keep the form that the helper printed on the machine of the tool.
 */
private fun notifyPathNotUpdated(executable: String, reason: String) {
  val separator = executable.lastIndexOfAny(charArrayOf('/', '\\'))
  val folder = if (separator > 0) executable.substring(0, separator) else executable
  val name = executable.substring(separator + 1)
  NotificationGroupManager.getInstance().getNotificationGroup("Python tool installation")
    .createNotification(
      PyBundle.message("python.tool.installation.path.not.updated.title", StringUtil.escapeXmlEntities(name)),
      PyBundle.message("python.tool.installation.path.not.updated.content",
                       StringUtil.escapeXmlEntities(name), StringUtil.escapeXmlEntities(folder), StringUtil.escapeXmlEntities(reason)),
      NotificationType.WARNING,
    )
    .notify(null)
}

private val LOG = fileLogger()
