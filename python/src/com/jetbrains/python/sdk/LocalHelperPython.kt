// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.project.Project
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.eel.provider.localEel
import com.intellij.python.community.services.systemPython.SystemPythonService
import com.intellij.python.pyproject.model.evolution.findMainEvoPyProjectIfReady
import com.intellij.python.pyproject.model.evolution.getInterpreterIfReady
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.flavor
import com.intellij.python.sdk.backend.getPythonInfo
import com.intellij.python.sdk.backend.isTargetBased
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.jetbrains.python.PythonBinary
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.project
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.sdk.flavors.CPythonSdkFlavor
import org.jetbrains.annotations.ApiStatus

/**
 * A local Python that runs a helper. The helper does not need the interpreter of the project, for example the converter
 * of a coverage report. [languageLevel] is the language level of [binary], so the caller can select a helper that it runs.
 */
@ApiStatus.Internal
data class LocalHelperPython(val binary: PythonBinary, val languageLevel: LanguageLevel)

/**
 * The local Python for a helper, see [LocalHelperPython].
 *
 * It is the interpreter of [pyProject] when that is a local CPython. Else it is the interpreter of the main Python
 * project of [project], under the same condition. Else it is the best system Python of the local machine. Without
 * [project], only a system Python is used. The result is `null` when the machine has no Python. The function reads the
 * snapshot and does not wait for it.
 *
 * The interpreter of an untrusted project is never used. The files of such a project can put any binary in the place
 * of its interpreter, and a caller can start the result without the trust check of the exec service. The SDK table is
 * not used either, because it holds the SDKs of all projects, also of the untrusted ones.
 */
@ApiStatus.Internal
suspend fun findLocalHelperPython(project: Project?, pyProject: PyProject?): LocalHelperPython? {
  val interpreters = listOfNotNull(
    pyProject?.takeIf { TrustedProjects.isProjectTrusted(it.project) }?.getInterpreterIfReady(),
    project?.takeIf { TrustedProjects.isProjectTrusted(it) }?.findMainEvoPyProjectIfReady()?.interpreter,
  )
  for (interpreter in interpreters) {
    interpreter.asLocalHelperPython()?.let { return it }
  }
  val systemPython = SystemPythonService().findSystemPythons(localEel).firstOrNull() ?: return null
  return LocalHelperPython(systemPython.pythonBinary, systemPython.pythonInfo.languageLevel)
}

/** [findLocalHelperPython] for a caller that cannot suspend, such as Java code. */
@ApiStatus.Internal
@RequiresBackgroundThread
fun findLocalHelperPythonBlocking(project: Project?, pyProject: PyProject?): LocalHelperPython? =
  runBlockingMaybeCancellable { findLocalHelperPython(project, pyProject) }

/** This interpreter as a [LocalHelperPython], or `null` when it is not a local CPython or its version is not known. */
private fun PythonInterpreter.asLocalHelperPython(): LocalHelperPython? {
  val binary = pythonBinaryPath ?: return null
  return when {
    isTargetBased -> null
    binary.getEelDescriptor() != LocalEelDescriptor -> null
    flavor !is CPythonSdkFlavor -> null
    else -> getPythonInfo().successOrNull?.let { LocalHelperPython(binary, it.languageLevel) }
  }
}
