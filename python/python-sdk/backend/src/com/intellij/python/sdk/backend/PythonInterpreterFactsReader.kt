// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.sdk.backend

import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.jetbrains.python.errorProcessing.PyResult
import org.jetbrains.annotations.ApiStatus

/**
 * Reads the facts of a new interpreter of the project: it runs the interpreter for its version and `sys.path` and
 * writes them, see [PythonInterpreterDetails.writeFacts]. The roots follow from the facts. [PythonInterpreterRegistry]
 * calls it for each interpreter it registers. The interpreter updater implements it, and this module cannot depend on
 * the updater.
 */
@ApiStatus.Internal
interface PythonInterpreterFactsReader {
  /**
   * Reads the facts of [interpreter], see [PythonInterpreterFactsReader]. It returns when the facts are written. A failure
   * means that the interpreter does not run, so the registry does not register it.
   */
  suspend fun readFacts(interpreter: PythonInterpreter): PyResult<Unit>

  companion object {
    fun getInstance(project: Project): PythonInterpreterFactsReader = project.service()
  }
}
