// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.restructuredtext.python

import com.intellij.openapi.application.ApplicationManager
import com.jetbrains.python.configuration.findModuleInterpreterIfReady
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.VirtualFile
import com.jetbrains.python.PyBundle
import com.jetbrains.python.PythonHelper.REST_RUNNER
import com.jetbrains.python.sdk.PySdkUtil
import org.jetbrains.annotations.ApiStatus

/**
 * Renders [text] of [virtualFile] to HTML for the preview. The pair is the HTML and the error output.
 *
 * The `raw` directive and the directives that insert a file are off. The preview runs JavaScript, so a raw block of a
 * file could read the preview, and an inserted file could put a local file into it.
 */
@ApiStatus.Internal
fun toHtml(text: String, virtualFile: VirtualFile, project: Project): Pair<String, String>? {
  val module = ApplicationManager.getApplication().runReadAction<Module?> {
    ProjectFileIndex.getInstance(project).getModuleForFile(virtualFile)
  } ?: return null
  val interpreter = findModuleInterpreterIfReady(module) ?: return Pair("", PyBundle.message("python.sdk.no.interpreter.configured.warning"))
  val commandLine = REST_RUNNER.newCommandLine(interpreter, listOf("rst2html", "--no-raw", "--no-file-insertion"))
  val output = PySdkUtil.getProcessOutput(commandLine, virtualFile.parent.path, null, 5000,
                                          text.toByteArray(Charsets.UTF_8), false)
  return if (output.isCancelled || output.isTimeout)
    Pair("", PythonRestBundle.message("python.rest.failed.to.generate.html"))
  else {
    return Pair(applySphinx(output.stdout), "<h3>" + PythonRestBundle.message("python.rest.error.output") + "</h3>" + output.stderr)
  }
}
