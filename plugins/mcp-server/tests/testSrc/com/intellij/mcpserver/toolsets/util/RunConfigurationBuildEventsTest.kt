// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.mcpserver.toolsets.util

import com.intellij.build.BuildProgressDispatcher
import com.intellij.build.DefaultBuildDescriptor
import com.intellij.build.events.MessageEvent
import com.intellij.build.events.StartBuildEvent
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class RunConfigurationBuildEventsTest {
  private val project by projectFixture()

  @Test
  fun `collects events of a registered observable until the run disposes the listener`() {
    val dispatcher = BuildProgressDispatcher(project)
    val errors = RunConfigurationBuildErrors { 42L }
    val disposable = Disposer.newDisposable()
    try {
      errors.listen(project, disposable)
      dispatcher.notifyBuildEvent(42L, StartBuildEvent.builder("Build", DefaultBuildDescriptor(42L, "Build", "/project", 0)).build())
      dispatcher.notifyBuildEvent(42L, MessageEvent.builder("Compiler executable not found", MessageEvent.Kind.ERROR).build())
      assertEquals("Compiler executable not found", errors.getErrorText())
    }
    finally {
      Disposer.dispose(disposable)
    }

    dispatcher.notifyBuildEvent(42L, MessageEvent.builder("Late failure", MessageEvent.Kind.ERROR).build())
    assertEquals("Compiler executable not found", errors.getErrorText())
  }
}
