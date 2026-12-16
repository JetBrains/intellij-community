// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.browsers

import com.intellij.ide.IdeBundle
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.JBProtocolCommand
import com.intellij.openapi.application.JBProtocolCommandRouter
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * Tests which `jetbrains://` links [BrowserLauncherImpl] runs in this IDE rather than in a browser.
 *
 * Local links are checked through [JBProtocolCommand.runsInThisIde]. The launcher needs a non-headless IDE to run them.
 */
@TestApplication
class BrowserLauncherProtocolCommandTest {
  private class TestCommand(command: String = TEST_COMMAND) : JBProtocolCommand(command) {
    override suspend fun execute(target: String?, parameters: Map<String, String>, fragment: String?): String? = null
  }

  private class RecordingOpener : UrlOpener() {
    val reached = mutableListOf<String>()

    override fun openUrl(browser: WebBrowser, url: String, project: Project?): Boolean {
      reached += url
      return true
    }
  }

  private val opener = RecordingOpener()

  @BeforeEach
  fun registerExtensions(@TestDisposable disposable: Disposable) {
    ExtensionPointName<JBProtocolCommand>("com.intellij.jbProtocolCommand").point.registerExtension(TestCommand(), disposable)
    JBProtocolCommandRouter.EP_NAME.point.registerExtension(object : JBProtocolCommandRouter {
      override fun getTarget(toolName: String, commandName: String): JBProtocolCommandRouter.Target? =
        JBProtocolCommandRouter.Target.THIS_IDE.takeIf { toolName == TEST_TOOL }
    }, disposable)
    UrlOpener.EP_NAME.point.registerExtension(opener, disposable)
  }

  @ParameterizedTest
  @ValueSource(strings = ["open", "tool", TEST_TOOL])
  fun `a registered command runs here for this IDE or a generic tool`(toolName: String) {
    assertTrue(JBProtocolCommand.runsInThisIde("$toolName/$TEST_COMMAND/target?id=1"))
  }

  @Test
  fun `an unknown command for this IDE reports its error locally`(): Unit = timeoutRunBlocking {
    val query = "$TEST_TOOL/missing_command/target"
    assertTrue(JBProtocolCommand.runsInThisIde(query))
    assertEquals(IdeBundle.message("jb.protocol.unknown.command", "missing_command"), JBProtocolCommand.execute(query).message())
  }

  @Test
  fun `removing a command handler keeps its local tool route`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    val commandDisposable = Disposer.newDisposable(disposable)
    ExtensionPointName<JBProtocolCommand>("com.intellij.jbProtocolCommand").point.registerExtension(TestCommand("removed_command"), commandDisposable)
    val query = "$TEST_TOOL/removed_command"
    assertTrue(JBProtocolCommand.runsInThisIde(query))

    Disposer.dispose(commandDisposable)

    assertTrue(JBProtocolCommand.runsInThisIde(query))
    assertEquals(IdeBundle.message("jb.protocol.unknown.command", "removed_command"), JBProtocolCommand.execute(query).message())
  }

  @ParameterizedTest
  @ValueSource(strings = ["open", "tool", "another-tool"])
  fun `an unknown command without a local tool reaches the browser`(toolName: String) {
    assertOpensExternally("$toolName/missing_command/target")
  }

  @Test
  fun `a registered command for another tool reaches the browser`() {
    assertOpensExternally("another-tool/$TEST_COMMAND/target")
  }

  @ParameterizedTest
  @ValueSource(strings = [TEST_TOOL, "open", "tool", "another-tool"])
  fun `a download link reaches Toolbox`(toolName: String) {
    assertOpensExternally("$toolName/download?url=https://matterhorn.labs.jb.gg/project.zip")
  }

  @Test
  fun `the Toolbox route takes priority over a registered command`(@TestDisposable disposable: Disposable) {
    ExtensionPointName<JBProtocolCommand>("com.intellij.jbProtocolCommand").point.registerExtension(TestCommand("download"), disposable)

    assertOpensExternally("$TEST_TOOL/download?url=https://matterhorn.labs.jb.gg/project.zip")
  }

  @Test
  fun `a link without a command name reaches the browser`() {
    assertOpensExternally("open")
  }

  private fun assertOpensExternally(query: String) {
    val link = "jetbrains://$query"
    assertFalse(JBProtocolCommand.runsInThisIde(query))

    BrowserLauncherImpl().browse(link, WebBrowserManager.getInstance().browsers.first(), project = null)

    assertEquals(listOf(link), opener.reached)
  }
}

private const val TEST_COMMAND = "browser_launcher_test"
private const val TEST_TOOL = "browser_launcher_test_tool"
