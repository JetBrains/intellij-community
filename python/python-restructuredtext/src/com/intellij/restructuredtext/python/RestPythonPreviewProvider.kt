// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.restructuredtext.python

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.eel.provider.utils.stderrString
import com.intellij.platform.eel.provider.utils.stdoutString
import com.intellij.python.community.execService.Args
import com.intellij.python.community.execService.ExecOptions
import com.intellij.python.community.execService.ExecService
import com.intellij.python.community.execService.python.PyHelper
import com.intellij.python.community.execService.python.StdInProvider
import com.intellij.python.community.execService.python.advancedApi.ExecutablePython
import com.intellij.python.community.execService.python.advancedApi.executeHelperAdvanced
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.jetbrains.python.PyBundle
import com.jetbrains.python.Result
import com.jetbrains.python.project.PyProject.Companion.asPyProject
import com.jetbrains.python.sdk.findLocalHelperPython
import org.jetbrains.annotations.ApiStatus
import kotlin.time.Duration.Companion.seconds

/** The RST helper, see `PythonHelper.REST_RUNNER`. */
private val REST_RUNNER: PyHelper = PyHelper("rest_runners/rst2smth.py")

/**
 * Renders [text] of [virtualFile] to HTML for the preview. The pair is the HTML and the error output.
 *
 * The helper runs on the local helper Python of the file, see [findLocalHelperPython], so an untrusted project does not
 * run its interpreter. The helper dependencies are for Python 3 only.
 *
 * The `raw` directive and the directives that insert a file are off. The preview runs JavaScript, so a raw block of a
 * file could read the preview, and an inserted file could put a local file into it.
 */
@ApiStatus.Internal
@RequiresBackgroundThread
fun toHtml(text: String, virtualFile: VirtualFile, project: Project): Pair<String, String> {
  val module = runReadAction { ProjectFileIndex.getInstance(project).getModuleForFile(virtualFile) }
  return runBlockingMaybeCancellable {
    val python = findLocalHelperPython(project, module?.asPyProject())
                 ?: return@runBlockingMaybeCancellable Pair("", PyBundle.message("python.sdk.no.interpreter.configured.warning"))
    if (python.languageLevel.isPython2) {
      return@runBlockingMaybeCancellable Pair("", PythonRestBundle.message("python.rest.preview.python3.needed"))
    }
    val result = ExecService().executeHelperAdvanced(
      python = ExecutablePython.vanillaExecutablePython(python.binary),
      helper = REST_RUNNER,
      args = Args("rst2html", "--no-raw", "--no-file-insertion"),
      options = ExecOptions(timeout = 5.seconds),
      stdInProvider = StdInProvider(text.toByteArray(Charsets.UTF_8)),
      processOutputTransformer = { output ->
        // docutils exits with a non-zero code when it stops on an error, and its error output says why.
        Result.success(when (output.exitCode) {
                         0 -> Pair(applySphinx(output.stdoutString), "")
                         else -> Pair("", errorOutputHtml(output.stderrString))
                       })
      },
    )
    result.getOr { return@runBlockingMaybeCancellable Pair("", errorOutputHtml(it.error.message)) }
  }
}

/**
 * [output] under the heading of the error output. The output can quote lines of the file, and the preview shows it as
 * HTML, so it is escaped.
 */
private fun errorOutputHtml(output: String): String =
  "<h3>" + PythonRestBundle.message("python.rest.error.output") + "</h3>" + StringUtil.escapeXmlEntities(output)
