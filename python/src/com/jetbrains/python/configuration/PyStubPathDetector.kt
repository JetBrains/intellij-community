// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.configuration

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.annotations.ApiStatus

/**
 * Tells if a class root of an interpreter holds stubs. The interpreter paths editor does not show such a root.
 */
@ApiStatus.Internal
interface PyStubPathDetector {
  companion object {
    private val EP_NAME: ExtensionPointName<PyStubPathDetector> =
      ExtensionPointName.create("com.jetbrains.python.configuration.pyStubPathDetector")

    fun isStubPath(file: VirtualFile): Boolean = EP_NAME.extensionList.any { it.isStubPath(file) }
  }

  fun isStubPath(file: VirtualFile): Boolean
}
