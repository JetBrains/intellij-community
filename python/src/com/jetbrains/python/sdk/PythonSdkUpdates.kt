// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk

import com.intellij.openapi.project.Project
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreterUpdateRequest
import com.intellij.python.sdk.backend.PythonInterpreterUpdater
import com.jetbrains.python.errorProcessing.PyResult
import org.jetbrains.annotations.ApiStatus

/** An update that a user asked for: it reads the packages too. */
private val USER_UPDATE = PythonInterpreterUpdateRequest(packages = true, background = false)

/**
 * Updates [interpreter] in [project] and waits until its facts are read, see [PythonInterpreterUpdater.update]. The
 * skeletons and the other later steps run on in the background.
 */
@ApiStatus.Internal
suspend fun updateInterpreterFacts(interpreter: PythonInterpreter, project: Project): PyResult<Unit> =
  PythonInterpreterUpdater.getInstance(project).update(interpreter, USER_UPDATE)
