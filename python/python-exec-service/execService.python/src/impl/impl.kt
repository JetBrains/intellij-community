// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.community.execService.python.impl

import com.intellij.openapi.util.NlsSafe
import com.intellij.python.community.execService.Args
import com.intellij.python.community.execService.BinOnEel
import com.intellij.python.community.execService.BinOnTarget
import com.intellij.python.community.execService.ExecOptions
import com.intellij.python.community.execService.ExecService
import com.intellij.python.community.execService.ZeroCodeStdoutParserTransformer
import com.intellij.python.community.execService.ZeroCodeStdoutTransformerBool
import com.intellij.python.community.execService.ZeroCodeStdoutTransformerTyped
import com.intellij.python.community.execService.impl.transformerToHandler
import com.intellij.python.community.execService.python.advancedApi.ExecutablePython
import com.intellij.python.community.execService.python.advancedApi.executePythonAdvanced
import com.intellij.python.community.execService.python.impl.PyExecPythonBundle.message
import com.jetbrains.python.PythonInfo
import com.jetbrains.python.Result
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.errorProcessing.getOr
import com.jetbrains.python.packaging.requirement.PyRequirementEnvMarkerType
import com.jetbrains.python.psi.LanguageLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.intellij.lang.annotations.Language
import kotlin.io.path.pathString
import kotlin.time.Duration.Companion.minutes

private const val SYS_MODULE = "sys"
private const val IS_GIL_ENABLED_FUNCTION = "_is_gil_enabled"

/**
 * The options that keep the machine of the user out of the answer.
 *
 * `-S` does not import `site`, so a `.pth` file runs no startup hook. Such a hook can reach a network, and it ran on
 * every start of the interpreter before, see PY-88315. The command needs nothing that `site` provides: the version and
 * the threading model come from the interpreter itself, and the kind of environment comes from the file system layout.
 * `-E` and `-s` drop the `PYTHON*` variables and the site directory of the user, and `-B` writes no `.pyc`.
 *
 * `-I` says all of this in one option, but Python 2.7 does not know it, and this still reports a 2.7 interpreter.
 */
private val PYTHON_INFO_ARGS = arrayOf("-E", "-s", "-S", "-B", "-c")

/** The first word of the line of the environment markers that [PYTHON_INFO_CMD] prints. */
private const val MARKERS_LINE_PREFIX = "pep508"

/**
 * The PEP 508 environment markers that [PYTHON_INFO_CMD] reports, in the order of its line, with the Python expression of
 * each, as `packaging.markers.default_environment` computes it. `i` is `sys.implementation`, or `None` on Python 2.
 */
private val MARKER_EXPRESSIONS: List<Pair<PyRequirementEnvMarkerType, String>> = listOf(
  PyRequirementEnvMarkerType.OS_NAME to "os.name",
  PyRequirementEnvMarkerType.SYS_PLATFORM to "sys.platform",
  PyRequirementEnvMarkerType.PLATFORM_MACHINE to "platform.machine()",
  PyRequirementEnvMarkerType.PLATFORM_PYTHON_IMPLEMENTATION to "platform.python_implementation()",
  PyRequirementEnvMarkerType.PLATFORM_RELEASE to "platform.release()",
  PyRequirementEnvMarkerType.PLATFORM_SYSTEM to "platform.system()",
  PyRequirementEnvMarkerType.PLATFORM_VERSION to "platform.version()",
  PyRequirementEnvMarkerType.PYTHON_VERSION to "'.'.join(platform.python_version_tuple()[:2])",
  PyRequirementEnvMarkerType.PYTHON_FULL_VERSION to "platform.python_version()",
  PyRequirementEnvMarkerType.IMPLEMENTATION_VERSION to
    "'%d.%d.%d' % tuple(i.version[:3]) + ('' if i.version[3] == 'final' else i.version[3][0] + str(i.version[4]))",
  PyRequirementEnvMarkerType.IMPLEMENTATION_NAME to "i.name",
)

/**
 * Prints the environment markers on one line, after [MARKERS_LINE_PREFIX]: the values of [MARKER_EXPRESSIONS], in their
 * order, separated by tabs. A value that fails is empty, and it costs no other line: the version comes first.
 */
@Language("Python")
private val MARKERS_CODE: String = """
  import os, platform
  i = getattr(sys, 'implementation', None)
  def f(g):
      try:
          return str(g()).replace(chr(9), ' ').replace(chr(10), ' ')
      except Exception:
          return ''
  print('$MARKERS_LINE_PREFIX' + chr(9) + chr(9).join([f(g) for g in [${MARKER_EXPRESSIONS.joinToString { "lambda: ${it.second}" }}]]))
""".trimIndent()

/**
 * Prints the version of the interpreter on one line, `True` when the GIL is on on the next line, and the environment
 * markers on the last line, see [MARKERS_CODE].
 *
 * One process answers all of them. An environment can run a startup hook on each start of the interpreter, so the
 * number of starts matters, see PY-88315. `sys.version` also removes the need for `--version`, which Python 2 writes to
 * `stderr`, see https://bugs.python.org/issue18338. The markers run through `exec` of one string, so the command stays
 * on one line and a failure of a marker is caught.
 */
@Language("Python")
private val PYTHON_INFO_CMD: String =
  "from __future__ import print_function; import $SYS_MODULE; " +
  "print($SYS_MODULE.version.split()[0]); " +
  "print($SYS_MODULE.$IS_GIL_ENABLED_FUNCTION()) " +
  "if hasattr($SYS_MODULE, '$IS_GIL_ENABLED_FUNCTION') and callable(getattr($SYS_MODULE, '$IS_GIL_ENABLED_FUNCTION')) " +
  "else print(True); " +
  "exec(${pythonStringLiteral(MARKERS_CODE)})"

/** [text] as a Python string literal on one line. */
private fun pythonStringLiteral(text: String): String =
  "'" + text.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n") + "'"

internal suspend fun ExecService.validatePythonAndGetInfoImpl(python: ExecutablePython): PyResult<PythonInfo> =
  withContext(Dispatchers.IO) {
    val handler = transformerToHandler(processOutputTransformer = ZeroCodeStdoutParserTransformer { stdout ->
      parsePythonInfo(python, stdout)
    })
    val args = Args(*PYTHON_INFO_ARGS, PYTHON_INFO_CMD)
    val pythonInfo = executePythonAdvanced(python, args, ExecOptions(timeout = 1.minutes), handler)
      .getOr(message("python.cannot.exec", python.userReadableName)) { return@withContext it }
    return@withContext Result.success(pythonInfo)
  }

/**
 * Reads the lines that [PYTHON_INFO_CMD] prints: the version and the threading model, then the markers.
 *
 * The last lines, because anything an environment prints of its own comes first, while the interpreter starts. A line
 * of markers that is missing gives no markers, and the two lines before it still give the version.
 */
private fun parsePythonInfo(python: ExecutablePython, stdout: String): Result<PythonInfo, @NlsSafe String> {
  val all = stdout.lines().map { it.trim() }.filter { it.isNotEmpty() }
  val markersLine = all.lastOrNull()?.takeIf { it == MARKERS_LINE_PREFIX || it.startsWith(MARKERS_LINE_PREFIX + "\t") }
  val lines = (if (markersLine != null) all.dropLast(1) else all).takeLast(2)
  val version = if (lines.size == 2) lines[0] else null
  val languageLevel = version?.let { LanguageLevel.fromPythonVersionSafe(it) }
                      ?: return Result.failure(message("python.get.version.wrong.version", python.userReadableName, stdout))
  val gilEnabled = when (lines[1]) {
    "True" -> true
    "False" -> false
    else -> return Result.failure(message("python.check.threading.fail"))
  }
  val markers = markersLine?.let(::parseMarkers).orEmpty()
  return Result.success(PythonInfo(languageLevel, freeThreaded = !gilEnabled, version = version, markers = markers))
}

/** The markers of the line that [MARKERS_CODE] prints. An empty value is a marker that the interpreter did not report. */
private fun parseMarkers(line: String): Map<PyRequirementEnvMarkerType, String> {
  val values = line.removePrefix(MARKERS_LINE_PREFIX).removePrefix("\t").split('\t')
  return MARKER_EXPRESSIONS.zip(values)
    .filter { (_, value) -> value.isNotEmpty() }
    .associate { (marker, value) -> marker.first to value }
}

internal suspend fun ExecService.execGetStdoutBoolImpl(python: ExecutablePython, command: @NlsSafe String): PyResult<Boolean> =
  execGetStdoutImpl(python, command, ZeroCodeStdoutTransformerBool)

internal suspend fun <T : Any> ExecService.execGetStdoutImpl(
  python: ExecutablePython,
  command: @NlsSafe String,
  transformer: ZeroCodeStdoutTransformerTyped<T>,
): PyResult<T> = withContext(Dispatchers.IO) {
  val options = ExecOptions(timeout = 1.minutes)
  val result = executePythonAdvanced(
    python,
    Args("-c", command),
    processInteractiveHandler = transformerToHandler(processOutputTransformer = transformer),
    options = options
  ).getOr(message("python.cannot.exec", python.userReadableName)) { return@withContext it }
  return@withContext Result.success(result)
}

private val ExecutablePython.userReadableName: @NlsSafe String
  get() =
    (listOf(when (binary) {
              is BinOnEel -> binary.path.pathString
              is BinOnTarget -> binary
            }) + args).joinToString(" ")

