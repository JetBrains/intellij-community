// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.nonModalWelcomeScreen

import com.intellij.openapi.wm.ToolWindow
import com.intellij.platform.ide.nonModalWelcomeScreen.rightTab.WelcomeScreenTabFocusState
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy

/** Checks which side of the welcome window gets the startup focus. */
@TestApplication
internal class WelcomeScreenStartupFocusTest {
  @Test
  fun `the project view gets the startup focus beside a tab without a focus target`() {
    assertEquals(listOf("activate"), startupCalls(contentStatesFocusTarget = false))
  }

  @Test
  fun `the project view only shows beside a tab that names its focus target`() {
    assertEquals(listOf("show"), startupCalls(contentStatesFocusTarget = true))
  }

  private fun startupCalls(contentStatesFocusTarget: Boolean): List<String> {
    val calls = mutableListOf<String>()
    val projectView = Proxy.newProxyInstance(ToolWindow::class.java.classLoader, arrayOf(ToolWindow::class.java)) { _, method, _ ->
      calls.add(method.name)
      null
    } as ToolWindow
    val focusState = WelcomeScreenTabFocusState(testProject("WelcomeProject"))
    focusState.contentStatesFocusTarget = contentStatesFocusTarget
    showProjectViewOnStartup(projectView, focusState)
    return calls
  }
}
