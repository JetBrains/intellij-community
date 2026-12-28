// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk.configuration

import com.intellij.python.pytools.backend.PyTool
import com.intellij.python.sdk.backend.PIP_MANAGER
import com.intellij.python.sdk.backend.PyToolProblem
import com.intellij.python.sdk.backend.problemOn
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.eelDescriptor
import org.jetbrains.annotations.ApiStatus

/**
 * This offer, or [CreateInterpreterInfo.BrokenTool] when it needs [tool] to make an environment and [tool] does not start
 * on the machine of [pyProject], see [problemOn]. Any other offer stays: an existing environment works without its tool.
 */
@ApiStatus.Internal
suspend fun CreateInterpreterInfo.orBrokenTool(pyProject: PyProject, tool: PyTool): CreateInterpreterInfo {
  // The pip manager stands for an environment that no tool manages.
  if (this !is CreateInterpreterInfo.WillCreateEnv || tool.fusId == PIP_MANAGER) return this
  return when (val problem = tool.problemOn(pyProject.eelDescriptor)) {
    is PyToolProblem.Broken -> CreateInterpreterInfo.BrokenTool(tool, problem.message)
    // The configurator found the tool a moment ago, and it answers for a missing one itself.
    is PyToolProblem.Missing, null -> this
  }
}
