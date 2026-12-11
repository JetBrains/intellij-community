// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk

import com.intellij.openapi.project.Project
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreterFactsReader
import com.intellij.python.sdk.backend.impl.presentation
import com.jetbrains.python.PyBundle
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.errorProcessing.getOr

/** Reads the facts of a new interpreter with the awaited steps of an update, see [updateInterpreterFacts]. */
internal class PythonInterpreterUpdaterFactsReader(private val project: Project) : PythonInterpreterFactsReader {
  override suspend fun readFacts(interpreter: PythonInterpreter): PyResult<Unit> {
    val cannotSetUp = PyBundle.message("python.sdk.cannot.setup.sdk", interpreter.presentation().name)
    updateInterpreterFacts(interpreter, project).getOr(cannotSetUp) { return it }
    return PyResult.success(Unit)
  }
}
