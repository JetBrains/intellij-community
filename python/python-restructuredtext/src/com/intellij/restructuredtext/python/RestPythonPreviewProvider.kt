// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.restructuredtext.python

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.python.community.execService.Args
import com.intellij.python.community.execService.ExecOptions
import com.intellij.python.community.execService.ExecService
import com.intellij.python.community.execService.asBinToExec
import com.intellij.python.community.execService.python.PyHelper
import com.intellij.python.community.execService.python.StdInProvider
import com.intellij.python.community.execService.python.executeHelper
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
    val result = ExecService().executeHelper(python = python.binary.asBinToExec(),
                                             helper = REST_RUNNER,
                                             helperArgs = Args("rst2html", "--no-raw", "--no-file-insertion"),
                                             options = ExecOptions(timeout = 5.seconds),
                                             stdInProvider = StdInProvider(text.toByteArray(Charsets.UTF_8)))
    when (result) {
      is Result.Success -> Pair(applySphinx(result.result), "")
      is Result.Failure -> Pair("", "<h3>" + PythonRestBundle.message("python.rest.error.output") + "</h3>" + result.error.message)
    }
  }
}
