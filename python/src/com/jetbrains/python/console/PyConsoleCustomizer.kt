// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.console

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.jetbrains.python.project.PyProject
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
interface PyConsoleCustomizer {
  companion object {
    val EP_NAME: ExtensionPointName<PyConsoleCustomizer> =
      ExtensionPointName.create("com.jetbrains.python.console.customizer")
  }

  fun guessConsolePyProject(project: Project, contextPyProject: PyProject?): PyProject?
}
