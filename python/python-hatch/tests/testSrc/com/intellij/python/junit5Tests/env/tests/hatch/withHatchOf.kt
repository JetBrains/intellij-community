// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.env.tests.hatch

import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.python.hatch.HatchPyTool
import com.intellij.python.junit5Tests.framework.env.testHatchExecutable
import com.intellij.python.junit5Tests.framework.resolvePythonTool
import com.intellij.python.pytools.backend.getCustomExecutablePath
import com.intellij.python.pytools.backend.setCustomExecutablePath
import com.jetbrains.python.PythonBinary
import com.jetbrains.python.venvReader.VirtualEnvReader

/**
 * Runs [action] with the hatch of the environment of [python] as the hatch of the machine, and restores the old one. Hatch
 * keeps its data, its cache and its config in the folders of the test run, see `TestHatchDirs`.
 */
internal suspend fun <T> withHatchOf(python: PythonBinary, action: suspend () -> T): T {
  val hatch = testHatchExecutable(VirtualEnvReader().resolvePythonHomeFromPythonBinary(python).resolvePythonTool("hatch"))
  val hatchTool = HatchPyTool.getInstance()
  val eelDescriptor = hatch.getEelDescriptor()
  val previousHatch = hatchTool.getCustomExecutablePath(eelDescriptor)
  hatchTool.setCustomExecutablePath(eelDescriptor, hatch)
  try {
    return action()
  }
  finally {
    hatchTool.setCustomExecutablePath(eelDescriptor, previousHatch)
  }
}
