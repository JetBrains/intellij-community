// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.terminal

import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelPathBoundDescriptor
import com.intellij.platform.eel.EelProcess
import com.intellij.platform.eel.convertToJVMProcess
import com.intellij.platform.eel.isPosix
import com.intellij.util.asSafely
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
class TerminalProcessHolder internal constructor(
  val eelProcess: EelProcess,
  val eelApi: EelApi,
) {
  val isPosix: Boolean get() = eelApi.platform.isPosix

  val ptyProcess: Process = eelProcess.convertToJVMProcess()

  val descriptor: EelDescriptor get() = eelApi.descriptor

  override fun toString(): String {
    val root = eelApi.descriptor.asSafely<EelPathBoundDescriptor>()?.rootPath?.let { "(root=$it)" }.orEmpty()
    return "descriptor=${eelApi.descriptor}$root, platform=${eelApi.platform}, process=${ptyProcess::class.java.name})"
  }
}
