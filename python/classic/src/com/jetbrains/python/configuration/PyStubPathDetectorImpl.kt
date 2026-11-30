// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.configuration

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VirtualFile
import com.jetbrains.python.codeInsight.typing.PyBundledStubs
import com.jetbrains.python.codeInsight.typing.PyTypeShed
import com.jetbrains.python.sdk.legacy.PythonSdkUtil

internal class PyStubPathDetectorImpl : PyStubPathDetector {
  override fun isStubPath(file: VirtualFile): Boolean {
    val path = PythonSdkUtil.getSkeletonsRootPath(PathManager.getSystemPath())
    val skeletonRoot = StandardFileSystems.local().findFileByPath(path)
    return skeletonRoot != null && file.path.startsWith(skeletonRoot.path) ||
           PyTypeShed.isInside(file) ||
           PyBundledStubs.isInside(file)
  }
}
