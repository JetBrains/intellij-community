// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings

import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.containerEngine.EngineResult
import org.jetbrains.annotations.Nls

// We chose 200 characters at random. The value keeps one line of the error output short enough for a notice under the list.
// You can change this value freely.
private const val STDERR_LINE_LIMIT = 200

/**
 * Returns the localized reason to show for [result], or null when [result] is not a problem for the user.
 *
 * A [EngineResult.Success] is not a problem, also with an empty list.
 * [EngineResult.Unsupported] and [EngineResult.MissingContainer] are not a problem, because a listing that gives them found nothing.
 * A [EngineResult.Failure] gives its exit code and the first line of its error output.
 */
internal fun problemReason(result: EngineResult<*>): @Nls String? =
  when (result) {
    is EngineResult.Success -> null
    is EngineResult.Unsupported -> null
    is EngineResult.MissingPrerequisite -> result.reason
    is EngineResult.MissingContainer -> null
    is EngineResult.Failure -> failureReason(result)
  }

private fun failureReason(failure: EngineResult.Failure): @Nls String {
  val line = failure.stderr.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
    ?.let { StringUtil.shortenTextWithEllipsis(it, STDERR_LINE_LIMIT, 0) }
  val exitCode = failure.exitCode
  return when {
    exitCode != null && line != null ->
      ContainerEngineSettingsBundle.message("problem.cli.failed.exit.code.output", exitCode.toString(), line)
    exitCode != null -> ContainerEngineSettingsBundle.message("problem.cli.failed.exit.code", exitCode.toString())
    line != null -> ContainerEngineSettingsBundle.message("problem.cli.failed.output", line)
    else -> ContainerEngineSettingsBundle.message("problem.cli.failed")
  }
}
