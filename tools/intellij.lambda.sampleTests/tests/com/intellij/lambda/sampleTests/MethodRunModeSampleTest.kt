// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lambda.sampleTests

import com.intellij.ide.starter.driver.reused.ReusedProject
import com.intellij.ide.starter.ide.IdeRunMode
import com.intellij.idea.AppMode
import com.intellij.lambda.testFramework.junit.RunInMonolithAndSplitMode
import com.intellij.lambda.testFramework.starter.lambdaNoProjectConfiguration
import com.intellij.lambda.testFramework.utils.IdeWithLambda
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

/** A test method limits itself to some of the modes of its class. */
@RunInMonolithAndSplitMode
class MethodRunModeSampleTest {
  companion object {
    @ReusedProject
    private val project = lambdaNoProjectConfiguration
  }

  @Test
  @RunInMonolithAndSplitMode(IdeRunMode.SPLIT)
  fun `runs only in split mode`(ide: IdeWithLambda) = runBlocking {
    assert(ide.isRemoteDev) { "The method runs in monolith mode" }
    val isRemoteDevHost = ide.runInBackendGetResult("Check the mode of the backend") { AppMode.isRemoteDevHost() }
    assert(isRemoteDevHost == true) { "The backend is not a remote development host" }
  }

  @Test
  @RunInMonolithAndSplitMode(IdeRunMode.MONOLITH)
  fun `runs only in monolith mode`(ide: IdeWithLambda) = runBlocking {
    assert(!ide.isRemoteDev) { "The method runs in split mode" }
    val isRemoteDevHost = ide.runInBackendGetResult("Check the mode of the IDE") { AppMode.isRemoteDevHost() }
    assert(isRemoteDevHost == false) { "The monolith is a remote development host" }
  }
}
