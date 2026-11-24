// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.frontend

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.impl.LaterInvocator
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.RegisterToolWindowTask
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.terminal.frontend.session.TerminalSessionsManager
import com.intellij.terminal.frontend.toolwindow.TerminalTabsManagerListener
import com.intellij.terminal.frontend.toolwindow.TerminalToolWindowTab
import com.intellij.terminal.frontend.toolwindow.TerminalToolWindowTabBuilder
import com.intellij.terminal.frontend.toolwindow.TerminalToolWindowTabsManager
import com.intellij.terminal.frontend.toolwindow.getTerminalTab
import com.intellij.terminal.frontend.toolwindow.impl.TerminalToolWindowTabsManagerImpl
import com.intellij.terminal.frontend.toolwindow.impl.createTerminalTab
import com.intellij.terminal.frontend.toolwindow.impl.shouldUseReworkedTerminal
import com.intellij.terminal.frontend.view.TerminalView
import com.intellij.terminal.frontend.view.TerminalViewSessionState
import com.intellij.terminal.tests.reworked.util.TerminalTestUtil.setTerminalEngineForTest
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.replaceService
import com.intellij.ui.content.ContentFactory
import com.intellij.ui.content.ContentManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.future.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.TerminalEmulatorType
import org.jetbrains.plugins.terminal.TerminalEngine
import org.jetbrains.plugins.terminal.TerminalToolWindowFactory
import org.jetbrains.plugins.terminal.session.impl.TerminalWriteBytesEvent
import org.jetbrains.plugins.terminal.startup.TerminalProcessType
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.assertThrows
import kotlin.time.Duration.Companion.seconds
import org.mockito.Answers
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * Tests the tool-window tab management behavior of [TerminalToolWindowTabsManager]:
 * tab creation, adding to the content manager, attach/detach, listeners and closing.
 *
 * Only the test of the Eel connector starts a terminal session. The other tests use the
 * [com.intellij.terminal.frontend.toolwindow.TerminalToolWindowTabBuilder.deferSessionStartUntilUiShown]
 * option: the shell process is started only after the terminal component becomes showing, which never
 * happens in a headless test. So they spawn no real PTY process and need no mock of the session manager.
 */
@TestApplication
@Suppress("DEPRECATION")  // the deprecated Disposer.isDisposed is the simplest fit for these assertions
internal class TerminalToolWindowTabsManagerTest {
  private val project: Project by projectFixture()
  private val disposable: Disposable by disposableFixture()

  @Test
  fun `createTab adds the tab to the tool window and notifies listeners`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    withTerminalToolWindow { toolWindow, manager, listener ->
      val tab = manager.createTestTab(name = "Tab 1")

      assertThat(manager.tabs).containsExactly(tab)
      assertThat(toolWindow.contentManager.contents.toList()).containsExactly(tab.content)
      assertThat(tab.content.getTerminalTab()).isSameAs(tab)
      assertThat(tab.content.manager).isSameAs(toolWindow.contentManager)
      assertThat(tab.view.title.defaultTitle).isEqualTo("Tab 1")

      // terminalViewCreated is fired once (before the content is added), then tabAdded once.
      assertThat(listener.viewsCreated).containsExactly(tab.view)
      assertThat(listener.tabsAdded).containsExactly(tab)
      assertThat(listener.tabsDetached).isEmpty()
    }
  }

  @Test
  fun `createTabAsync adds the tab after editor class preparation`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    withTerminalToolWindow { toolWindow, manager, listener ->
      val tab = manager.createTabBuilder()
        .tabName("Async tab")
        .requestFocus(false)
        .deferSessionStartUntilUiShown(true)
        .createTabAsync()

      assertThat(manager.tabs).containsExactly(tab)
      assertThat(toolWindow.contentManager.contents.toList()).containsExactly(tab.content)
      assertThat(listener.viewsCreated).containsExactly(tab.view)
      assertThat(listener.tabsAdded).containsExactly(tab)
    }
  }

  @Test
  fun `createTerminalTab propagates a tab creation failure to the caller`() {
    setTerminalEngineForTest(TerminalEngine.REWORKED, disposable)
    assertThat(shouldUseReworkedTerminal()).isTrue()
    val failure = IllegalStateException("Cannot create the test tab")
    val builder = mock<TerminalToolWindowTabBuilder>(defaultAnswer = Answers.RETURNS_SELF)
    timeoutRunBlocking { whenever(builder.createTabAsync()).thenThrow(failure) }
    val manager = mock<TerminalToolWindowTabsManager> {
      on { createTabBuilder() } doReturn builder
    }
    project.replaceService(TerminalToolWindowTabsManager::class.java, manager, disposable)

    val thrown = assertThrows<IllegalStateException> {
      timeoutRunBlocking { createTerminalTab(project) }
    }
    assertThat(thrown).hasMessage(failure.message)
  }

  @Test
  fun `requestCreateTab completes in the modality of the request`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    withTerminalToolWindow { _, manager, listener ->
      val modalEntity = Any()
      LaterInvocator.enterModal(modalEntity)
      try {
        withContext(ModalityState.current().asContextElement()) {
          val tab = manager.createTabBuilder().requestFocus(false).requestCreateTab().await()
          assertThat(listener.tabsAdded).containsExactly(tab)
        }
      }
      finally {
        LaterInvocator.leaveModal(modalEntity)
      }
    }
  }

  @Test
  fun `createTab with shouldAddToToolWindow=false creates a detached tab`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    withTerminalToolWindow { toolWindow, manager, listener ->
      val tab = manager.createTestTab(name = "Detached", addToToolWindow = false)
      // This tab is never added to a content manager, so nothing owns its content. Unlike the other tests,
      // project disposal won't reach it (it stays a Disposer-tree root and would leak the project via its
      // close listener), so it must be disposed explicitly.
      try {
        assertThat(manager.tabs).isEmpty()
        assertThat(toolWindow.contentManager.contentCount).isEqualTo(0)
        assertThat(tab.content.manager).isNull()

        // The view is always created, but the tab is not added anywhere.
        assertThat(listener.viewsCreated).containsExactly(tab.view)
        assertThat(listener.tabsAdded).isEmpty()
      }
      finally {
        Disposer.dispose(tab.content)
      }
    }
  }

  @Test
  fun `attachTab adds a detached tab to the tool window`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    withTerminalToolWindow { toolWindow, manager, listener ->
      val tab = manager.createTestTab(name = "To attach", addToToolWindow = false)
      listener.clear()

      manager.attachTab(tab)

      assertThat(manager.tabs).containsExactly(tab)
      assertThat(toolWindow.contentManager.contents.toList()).containsExactly(tab.content)
      assertThat(tab.content.manager).isSameAs(toolWindow.contentManager)
      assertThat(listener.tabsAdded).containsExactly(tab)
    }
  }

  @Test
  fun `attachTab adds the tab to the explicitly provided content manager`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    withTerminalToolWindow { toolWindow, manager, listener ->
      val otherContentManager: ContentManager = ContentFactory.getInstance().createContentManager(false, project)
      val tab = manager.createTestTab(name = "In split", addToToolWindow = false)
      listener.clear()

      manager.attachTab(tab, otherContentManager)

      assertThat(otherContentManager.contents.toList()).containsExactly(tab.content)
      assertThat(tab.content.manager).isSameAs(otherContentManager)
      // The tab is not in the main tool window content manager, so it is not reported by `tabs`.
      assertThat(toolWindow.contentManager.contentCount).isEqualTo(0)
      assertThat(listener.tabsAdded).containsExactly(tab)
    }
  }

  @Test
  fun `detachTab removes the content without disposing it and notifies listeners`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    withTerminalToolWindow { toolWindow, manager, listener ->
      val tab = manager.createTestTab(name = "To detach")
      listener.clear()

      manager.detachTab(tab)

      assertThat(manager.tabs).isEmpty()
      assertThat(toolWindow.contentManager.contentCount).isEqualTo(0)
      assertThat(toolWindow.contentManager.contents.toList()).doesNotContain(tab.content)
      // The content is detached but not disposed, so the view and its process stay alive.
      assertThat(Disposer.isDisposed(tab.content)).isFalse()
      assertThat(tab.view.coroutineScope.isActive).isTrue()

      assertThat(listener.tabsDetached).containsExactly(tab)
      assertThat(listener.tabsAdded).isEmpty()
    }
  }

  @Test
  fun `detached tab can be attached back to the tool window`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    withTerminalToolWindow { toolWindow, manager, listener ->
      val tab = manager.createTestTab(name = "Round trip")
      manager.detachTab(tab)
      listener.clear()

      manager.attachTab(tab)

      assertThat(manager.tabs).containsExactly(tab)
      assertThat(toolWindow.contentManager.contents.toList()).containsExactly(tab.content)
      assertThat(Disposer.isDisposed(tab.content)).isFalse()
      assertThat(listener.tabsAdded).containsExactly(tab)
    }
  }

  @Test
  fun `closeTab removes and disposes the content and cancels the view scope`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    withTerminalToolWindow { toolWindow, manager, _ ->
      val tab = manager.createTestTab(name = "To close")

      manager.closeTab(tab)

      assertThat(manager.tabs).isEmpty()
      assertThat(toolWindow.contentManager.contentCount).isEqualTo(0)
      assertThat(Disposer.isDisposed(tab.content)).isTrue()
      // Disposing the content cancels the tab scope, which cancels the terminal view scope.
      assertThat(tab.view.coroutineScope.isActive).isFalse()
    }
  }

  @Test
  fun `tabs returns all opened tabs`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    withTerminalToolWindow { toolWindow, manager, _ ->
      val tab1 = manager.createTestTab(name = "One")
      val tab2 = manager.createTestTab(name = "Two")
      val tab3 = manager.createTestTab(name = "Three")

      assertThat(manager.tabs).containsExactlyInAnyOrder(tab1, tab2, tab3)
      assertThat(toolWindow.contentManager.contentCount).isEqualTo(3)
    }
  }

  @Test
  fun `emulatorType from the builder is exposed in the tab processOptions`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    withTerminalToolWindow { _, manager, _ ->
      val tab = manager.createTestTab(name = "Ghostty tab", emulatorType = TerminalEmulatorType.Ghostty)

      assertThat(tab.processOptions.emulatorType).isEqualTo(TerminalEmulatorType.Ghostty)
    }
  }

  @Test
  fun `emulatorType is null in processOptions when not specified`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    withTerminalToolWindow { _, manager, _ ->
      val tab = manager.createTestTab(name = "Default emulator tab")

      // Null means "unspecified": the session then uses TerminalEmulatorType.default.
      assertThat(tab.processOptions.emulatorType).isNull()
    }
  }

  @Test
  fun `each new tab gets its own id of a persistent session`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    withTerminalToolWindow { _, manager, _ ->
      val tabs = listOf(manager.createTestTab(name = "One"), manager.createTestTab(name = "Two"))

      assertThat(tabs.map { it.processOptions.persistentSessionId }).doesNotContainNull().doesNotHaveDuplicates()
    }
  }

  @Test
  @DisabledOnOs(OS.WINDOWS)
  @RegistryKey(key = "terminal.persistent.sessions", value = "true")
  fun `in monolith, a started Ghostty tab with an id uses the Eel connector`() = timeoutRunBlocking(30.seconds, context = Dispatchers.EDT) {
    withTerminalToolWindow { _, manager, _ ->
      val tab = manager.createTabBuilder()
        .shellCommand(listOf("/bin/sh", "-c", "read -r line"))
        .processType(TerminalProcessType.NON_SHELL)
        .emulatorType(TerminalEmulatorType.Ghostty)
        .closeOnProcessTermination(false)
        .requestFocus(false)
        .deferSessionStartUntilUiShown(false)
        .createTab()
      val session = tab.view.sessionDeferred.await()

      assertThat(tab.processOptions.persistentSessionId).isNotNull()
      assertThat(TerminalSessionsManager.getInstance(project).isPersistentSession(session)).isFalse()

      // Enter ends the process, so the test leaves no process.
      session.getInputChannel().send(TerminalWriteBytesEvent("\r".encodeToByteArray()))
      tab.view.sessionState.first { it == TerminalViewSessionState.Terminated }
      manager.closeTab(tab)
    }
  }

  private fun TerminalToolWindowTabsManager.createTestTab(
    name: String? = null,
    addToToolWindow: Boolean = true,
    contentManager: ContentManager? = null,
    emulatorType: TerminalEmulatorType? = null,
  ): TerminalToolWindowTab {
    return createTabBuilder()
      .tabName(name)
      .requestFocus(false)  // Avoid tool window activation in the headless environment
      .deferSessionStartUntilUiShown(true)  // Do not start a real terminal process
      .contentManager(contentManager)
      .shouldAddToToolWindow(addToToolWindow)
      .emulatorType(emulatorType)
      .createTab()
  }

  /**
   * Registers a fresh Terminal tool window, subscribes a [RecordingListener] and runs [body].
   */
  private suspend fun withTerminalToolWindow(
    body: suspend (toolWindow: ToolWindow, manager: TerminalToolWindowTabsManager, listener: RecordingListener) -> Unit,
  ) {
    val toolWindow = ToolWindowManager.getInstance(project)
      .registerToolWindow(RegisterToolWindowTask(id = TerminalToolWindowFactory.TOOL_WINDOW_ID))
    val listener = RecordingListener()
    project.messageBus.connect(disposable).subscribe(TerminalTabsManagerListener.TOPIC, listener)
    withTerminalToolWindowManager(project) { manager ->
      body(toolWindow, manager, listener)
    }
  }

  private class RecordingListener : TerminalTabsManagerListener {
    val viewsCreated: MutableList<TerminalView> = mutableListOf()
    val tabsAdded: MutableList<TerminalToolWindowTab> = mutableListOf()
    val tabsDetached: MutableList<TerminalToolWindowTab> = mutableListOf()

    override fun terminalViewCreated(view: TerminalView) {
      viewsCreated.add(view)
    }

    override fun tabAdded(tab: TerminalToolWindowTab) {
      tabsAdded.add(tab)
    }

    override fun tabDetached(tab: TerminalToolWindowTab) {
      tabsDetached.add(tab)
    }

    fun clear() {
      viewsCreated.clear()
      tabsAdded.clear()
      tabsDetached.clear()
    }
  }
}

/**
 * Performs some actions on the [TerminalToolWindowTabsManager] and then cleans it up by cancelling all children of its coroutine scope.
 * It is important to ensure that all editors created for Terminal View's using [com.intellij.terminal.frontend.view.impl.TerminalEditorFactory.createOutputEditor]
 * are released before [projectFixture] checks that all editors are released.
 * (because editors are released asynchronously in our case)
 */
internal suspend fun withTerminalToolWindowManager(project: Project, action: suspend (TerminalToolWindowTabsManager) -> Unit) {
  val manager = TerminalToolWindowTabsManager.getInstance(project) as TerminalToolWindowTabsManagerImpl
  try {
    action(manager)
  }
  finally {
    val managerJob = manager.coroutineScope.coroutineContext.job
    val children = managerJob.children
    children.forEach { it.cancel() }
    children.forEach { it.join() }
  }
}
