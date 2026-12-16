// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.community.junit5Tests.framework.conda

import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.python.community.impl.conda.CondaPyTool
import com.intellij.python.pytools.backend.getCustomExecutablePath
import com.intellij.python.pytools.backend.setCustomExecutablePath
import org.jetbrains.annotations.ApiStatus
import java.nio.file.Path

/**
 * Saves [conda] as the conda of its machine. The custom path is an application setting, so close the result to restore
 * the path that was there before.
 */
@ApiStatus.Internal
fun pinCondaPath(conda: Path): AutoCloseable {
  val tool = CondaPyTool.getInstance()
  val machine = conda.getEelDescriptor()
  val previous = tool.getCustomExecutablePath(machine)
  tool.setCustomExecutablePath(machine, conda)
  return AutoCloseable { tool.setCustomExecutablePath(machine, previous) }
}
