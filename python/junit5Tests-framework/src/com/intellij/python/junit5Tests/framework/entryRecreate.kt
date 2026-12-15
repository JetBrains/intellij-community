// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.framework

import com.intellij.python.pytools.backend.PyTool
import com.intellij.python.pytools.common.FusId
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreterKey
import com.intellij.python.sdk.common.PyEnvRef
import com.intellij.python.sdk.common.PyInterpreterRef
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.name
import com.jetbrains.python.sdk.configuration.CreateInterpreterInfo
import com.jetbrains.python.sdk.configuration.PyProjectSdkConfigurationExtension
import com.jetbrains.python.sdk.configuration.createInterpreter

/** The key of an interpreter library entry of [pyProject] that names the native environment of [manager] at [envRef]. */
fun entryKeyOf(pyProject: PyProject, manager: FusId, envRef: String): PythonInterpreterKey =
  PythonInterpreterKey(pyProject.baseDir, PyInterpreterRef(PyInterpreterRef.Mode.Native, manager, PyEnvRef(envRef)))

/**
 * The intention of the creator that a configurator of [tool] gives for the gone environment of [key], or `null` when
 * none gives one, see [PyProjectSdkConfigurationExtension.prepareSdkCreatorFor]. No tool runs.
 */
suspend fun recreateIntentionOf(tool: PyTool, pyProject: PyProject, key: PythonInterpreterKey): String? {
  val info = creatorFor(tool, pyProject, key) ?: return null
  check(info is CreateInterpreterInfo.WillCreateEnv) { "A gone environment is made, so the creator writes files, got $info" }
  return info.intentionName
}

/**
 * Makes the gone environment of [key] again with a configurator of [tool], and returns the interpreter that comes out.
 * The tool runs. Fails when no configurator of [tool] gives a creator, or when the creation fails.
 */
suspend fun recreateEnvironmentFor(tool: PyTool, pyProject: PyProject, key: PythonInterpreterKey): PythonInterpreter {
  val info = creatorFor(tool, pyProject, key) ?: error("No configurator of ${tool.fusId} gives a creator for $key")
  check(info is CreateInterpreterInfo.WillCreateEnv) { "A gone environment is made, so the creator writes files, got $info" }
  return info.createInterpreter(pyProject.name).orThrow()
}

/** The creator of the first configurator of [tool] that gives one. Two configurators can share one tool. */
private suspend fun creatorFor(tool: PyTool, pyProject: PyProject, key: PythonInterpreterKey): CreateInterpreterInfo? {
  val configurators = PyProjectSdkConfigurationExtension.configurators.filter { it.tool == tool }
  check(configurators.isNotEmpty()) { "A configurator of ${tool.fusId} must be registered" }
  return configurators.firstNotNullOfOrNull { it.prepareSdkCreatorFor(pyProject, key) }
}
