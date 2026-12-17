// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk

import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.python.community.execService.Args
import com.intellij.python.community.execService.BinaryToExec
import com.intellij.python.community.execService.ExecService
import com.intellij.python.community.execService.python.PyHelper
import com.intellij.python.community.execService.python.executeHelper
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
  val output = ExecService().executeHelper(pythonExecutable, PyHelper("pycharm_package_installer.py"), Args(*args)).getOr { return it }

  // The tool is installed and its path is reported below, so this is not a failure to hand to the caller. It is
  // not nothing either: the tool will not answer to its own name in a terminal, and the log is the only place
  // that says why. Showing it belongs to the settings page, which has no slot for a warning on a success yet.
  output.lineSequence().firstOrNull { it.startsWith(PATH_NOT_UPDATED_MARKER) }?.let { line ->
    LOG.warn("pycharm_package_installer.py left PATH alone: ${line.removePrefix(PATH_NOT_UPDATED_MARKER).trim()}")
  }

  return Result.success(Path.of(output.trimEnd().lines().last().trim()))
}

private val LOG = fileLogger()
