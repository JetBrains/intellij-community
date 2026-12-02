// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings

import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.settings.shared.EngineProblemDto

// We chose 200 characters at random. The value keeps one line of the error output short enough for a notice under the list.
// You can change this value freely.
private const val STDERR_LINE_LIMIT = 200

/**
 * Returns the problem to show for [result], or null when [result] is not a problem for the user.
 *
 * A [EngineResult.Success] is not a problem, also with an empty list.
 * [EngineResult.Unsupported] and [EngineResult.MissingContainer] are not a problem, because a listing that gives them found nothing.
 * A [EngineResult.Failure] gives its exit code and the first line of its error output.
 */
internal fun engineProblemOf(result: EngineResult<*>): EngineProblemDto? =
  when (result) {
    is EngineResult.Success -> null
    is EngineResult.Unsupported -> null
    is EngineResult.MissingPrerequisite -> EngineProblemDto.Reason(result.reason)
    is EngineResult.MissingContainer -> null
    is EngineResult.Failure -> EngineProblemDto.CliFailed(result.exitCode, firstErrorLine(result.stderr))
  }

private fun firstErrorLine(stderr: String): String? =
  stderr.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
    ?.let { StringUtil.shortenTextWithEllipsis(it, STDERR_LINE_LIMIT, 0) }
