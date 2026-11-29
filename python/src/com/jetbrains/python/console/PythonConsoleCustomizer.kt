// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.console

import com.intellij.openapi.project.Project
import com.jetbrains.python.project.PyProject

internal class PythonConsoleCustomizer : PyConsoleCustomizer {
  override fun guessConsolePyProject(project: Project, contextPyProject: PyProject?): PyProject? {
    return contextPyProject
  }
}