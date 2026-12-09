// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("TestNGTestData")

package com.intellij.testng.integration

import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.BazelTestUtil
import java.nio.file.Path

internal fun getTestDataUrl(relativePath: String): String {
  val root = if (BazelTestUtil.isUnderBazelTest) {
    BazelTestUtil.getFileFromBazelRuntime("@community//plugins/testng_rt/tests:testData/integration")
  }
  else {
    Path.of(PlatformTestUtil.getCommunityPath(), "plugins/testng_rt/tests/testData/integration")
  }
  return VfsUtilCore.pathToUrl(root.resolve(relativePath).toString())
}
