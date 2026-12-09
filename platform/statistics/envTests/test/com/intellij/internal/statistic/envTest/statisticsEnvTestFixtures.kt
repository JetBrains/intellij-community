// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.internal.statistic.envTest

import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.BazelTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import java.io.File
import kotlin.io.path.createDirectory
import kotlin.io.path.invariantSeparatorsPathString

internal fun getTestDataPath(): String {
  if (BazelTestUtil.isUnderBazelTest) {
    return BazelTestUtil.getFileFromBazelRuntime("@community//platform/statistics/envTests:testData").toString()
  }
  return FileUtil.toSystemIndependentName(PlatformTestUtil.getCommunityPath()) + "/platform/statistics/envTests/testData/"
}

/**
 * Starts a new [ApacheContainer] for each test. The container serves a copy of `testData/default_root`.
 *
 * The local root is a subdirectory of the temp directory, so it gets the default mode of a new directory.
 * Apache reads the local root as another user, and the temp directory itself is readable only by its owner.
 */
@TestOnly
internal fun apacheContainerFixture(): TestFixture<ApacheContainer> = testFixture("apacheContainerFixture") {
  val tempDir = tempPathFixture().init()
  val container = withContext(Dispatchers.IO) {
    val localRoot = tempDir.resolve("docker_server_root").createDirectory()
    FileUtil.copyDir(File("${getTestDataPath()}/default_root"), localRoot.toFile())
    ApacheContainer(localRoot.invariantSeparatorsPathString).also { it.start() }
  }
  initialized(container) {
    withContext(Dispatchers.IO) {
      container.stop()
    }
  }
}
