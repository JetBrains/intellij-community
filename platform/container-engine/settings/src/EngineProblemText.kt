// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings

import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.containerEngine.EngineCliCall
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.headline
import com.intellij.platform.containerEngine.settings.shared.EngineCallDto
import com.intellij.platform.containerEngine.settings.shared.EngineProblemDto

// We chose 200 characters at random. The value keeps one line of the output short enough for a popup.
// You can change this value freely.
private const val OUTPUT_LINE_LIMIT = 200

// We chose 12 lines at random. The value keeps the output of a failed call short enough for a popup.
// You can change this value freely.
private const val OUTPUT_LINE_COUNT = 12

/**
 * Returns the problem to show for [result], or null when [result] is not a problem for the user.
 *
 * A [EngineResult.Success] is not a problem, also with an empty list.
 * [EngineResult.Unsupported] and [EngineResult.MissingContainer] are not a problem, because a listing that gives them found nothing.
 * A [EngineResult.MissingPrerequisite] and a [EngineResult.Failure] give their title sentence, the same text as the other lists show.
 * That sentence is the cause sentence of the page.
 * The details are the call of the CLI and the last lines of its output. An unreadable answer keeps the first lines.
 * The page localizes the labels of the call.
 *
 * @param engineName the name of the engine without its context, for example `Docker`.
 */
internal fun engineProblemOf(result: EngineResult<*>, engineName: String): EngineProblemDto? =
  when (result) {
    is EngineResult.Success -> null
    is EngineResult.Unsupported -> null
    is EngineResult.MissingPrerequisite -> reasonOf(result.reason, result.call, null, fromStart = false)
    is EngineResult.MissingContainer -> null
    is EngineResult.Failure -> reasonOf(
      result.headline(engineName), result.call, result.stderr,
      fromStart = result.kind == EngineResult.Failure.Kind.UNREADABLE_OUTPUT,
    )
  }

private fun reasonOf(title: String, call: EngineCliCall?, stderr: String?, fromStart: Boolean): EngineProblemDto.Reason {
  val lines = outputLines(call?.output ?: stderr, fromStart)
  return EngineProblemDto.Reason(title, call?.toDto(), lines.filter { it != title })
}

private fun EngineCliCall.toDto(): EngineCallDto =
  EngineCallDto(
    commandLine.trim(),
    exitCode,
    when (noExitCode) {
      EngineCliCall.NoExitCode.NOT_STARTED -> EngineCallDto.NoExitCode.NOT_STARTED
      EngineCliCall.NoExitCode.TIMED_OUT -> EngineCallDto.NoExitCode.TIMED_OUT
      EngineCliCall.NoExitCode.UNKNOWN -> EngineCallDto.NoExitCode.UNKNOWN
    },
  )

/** Returns at most [OUTPUT_LINE_COUNT] non-blank lines of [output], from its start or from its end. */
private fun outputLines(output: String?, fromStart: Boolean): List<String> {
  val lines = output.orEmpty().lineSequence()
    .map { text -> text.filterNot { it.isISOControl() && it != '\t' }.trim() }
    .filter { it.isNotEmpty() }
    .map { StringUtil.shortenTextWithEllipsis(it, OUTPUT_LINE_LIMIT, 0) }
    .toList()
  return if (fromStart) lines.take(OUTPUT_LINE_COUNT) else lines.takeLast(OUTPUT_LINE_COUNT)
}
