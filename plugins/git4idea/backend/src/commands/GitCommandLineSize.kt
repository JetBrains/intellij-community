// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.commands

import com.intellij.openapi.util.SystemInfo
import com.intellij.util.execution.ParametersListUtil
import com.intellij.vcsUtil.VcsFileUtil

private val useByteLimit = SystemInfo.isMac || SystemInfo.isLinux

/** Count the executable and options in the same units as the path arguments. */
internal fun GitHandler.remainingCommandLineSpace(): Int {
  if (useByteLimit) {
    // Reserve space for the environment by limiting the argument list to 128 KiB.
    return 128 * 1024 - myCommandLine.getCommandLineList(null).sumOf { commandArgumentSize(it) }
  }
  return VcsFileUtil.FILE_PATH_LIMIT - myCommandLine.commandLineString.length
}

internal fun commandArgumentSize(argument: String): Int {
  // Each argument needs a trailing NUL on Unix or a separator on the command line.
  return if (useByteLimit) argument.toByteArray().size + 1 else ParametersListUtil.escape(argument).length + 1
}
