// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.codeFloatingToolbar

import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionToolbar
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.ex.CustomComponentAction
import com.intellij.openapi.actionSystem.impl.ActionButton
import com.intellij.openapi.actionSystem.impl.ActionButtonWithText
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.fileTypes.FileTypes
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupListener
import com.intellij.openapi.ui.popup.LightweightWindowEvent
import com.intellij.openapi.util.Disposer
import com.intellij.platform.util.coroutines.childScope
import com.intellij.psi.PsiFileFactory
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.EditorHintFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.ComponentUtil
import com.intellij.ui.popup.PopupDispatcher
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.Dimension
import java.awt.event.MouseEvent
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.JComponent
import javax.swing.JPanel

@OptIn(ExperimentalCoroutinesApi::class)
@TestApplication
internal class CodeFloatingToolbarTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  @Test
  fun `hovering over popup group button of newly shown toolbar does not click it`(): Unit = timeoutRunBlocking {
    val invocations = AtomicInteger(0)
    val trackedGroup = createTrackedDropdownGroup("Tracked", invocations)

    withToolbarFixture(extraActions = listOf(trackedGroup)) { toolbar, scheduler, _ ->
      val trackedButton = findButton(toolbar, "Tracked")

      dispatchHover(trackedButton, MouseEvent.MOUSE_ENTERED)
      // Advance virtual time well past the 300ms hover delay without clicking the button.
      advanceHoverTime(scheduler, 500)

      assertThat(invocations.get())
        .describedAs("Hovering over a dropdown button before any menu opens must not open the menu")
        .isEqualTo(0)
    }
  }

  @Test
  fun `hovering over popup group button opens no menu after toolbar shows again`(): Unit = timeoutRunBlocking {
    val invocations = AtomicInteger(0)
    val trackedGroup = createTrackedDropdownGroup("Tracked", invocations)

    withToolbarFixture(extraActions = listOf(trackedGroup)) { toolbar, scheduler, disposable ->
      val firstTrackedButton = findButton(toolbar, "Tracked")
      openAndCloseMenu(toolbar, findButton(toolbar, "Extract"), disposable)

      // The hint requests wait 50ms before the toolbar hides.
      toolbar.scheduleHide()
      advanceHoverTime(scheduler, 50)
      showToolbar(toolbar, scheduler)
      val trackedButton = findButton(toolbar, "Tracked")
      assertThat(trackedButton).describedAs("The toolbar must create new buttons when it shows again").isNotSameAs(firstTrackedButton)

      dispatchHover(trackedButton, MouseEvent.MOUSE_ENTERED)
      advanceHoverTime(scheduler, 500)

      assertThat(invocations.get())
        .describedAs("A menu opened before the toolbar shows again must not make the hover open a menu")
        .isEqualTo(0)
    }
  }

  @Test
  fun `hovering over popup group button opens no menu when toolbar hides during hover delay`(): Unit = timeoutRunBlocking {
    val invocations = AtomicInteger(0)
    val trackedGroup = createTrackedDropdownGroup("Tracked", invocations)

    withToolbarFixture(extraActions = listOf(trackedGroup)) { toolbar, scheduler, disposable ->
      val trackedButton = findButton(toolbar, "Tracked")
      openAndCloseMenu(toolbar, findButton(toolbar, "Extract"), disposable)

      dispatchHover(trackedButton, MouseEvent.MOUSE_ENTERED)
      advanceHoverTime(scheduler, 100)
      // The hint requests wait 50ms before the toolbar hides.
      toolbar.scheduleHide()
      advanceHoverTime(scheduler, 50)
      assertThat(withContext(Dispatchers.EDT) { toolbar.hintComponent }).describedAs("The toolbar must hide").isNull()
      advanceHoverTime(scheduler, 500)

      assertThat(invocations.get())
        .describedAs("A hover over a button of a hidden toolbar must not open a menu")
        .isEqualTo(0)
    }
  }

  @Test
  fun `hovering over popup group button opens no menu when button stops showing during hover delay`(): Unit = timeoutRunBlocking {
    val invocations = AtomicInteger(0)
    val trackedGroup = createTrackedDropdownGroup("Tracked", invocations)

    withToolbarFixture(extraActions = listOf(trackedGroup)) { toolbar, scheduler, disposable ->
      val trackedButton = findButton(toolbar, "Tracked")
      openAndCloseMenu(toolbar, findButton(toolbar, "Extract"), disposable)

      dispatchHover(trackedButton, MouseEvent.MOUSE_ENTERED)
      advanceHoverTime(scheduler, 100)
      // The hint popup closes with no hide event, as it does when another window opens.
      withContext(Dispatchers.EDT) {
        ComponentUtil.forceMarkAsShowing(checkNotNull(toolbar.hintComponent), false)
      }
      advanceHoverTime(scheduler, 500)

      assertThat(invocations.get())
        .describedAs("A hover over a button that no longer shows must not open a menu")
        .isEqualTo(0)
    }
  }

  @Test
  fun `hovering over popup group button opens menu at 300ms threshold after menu closes`(): Unit = timeoutRunBlocking {
    val invocations = AtomicInteger(0)
    val trackedGroup = createTrackedDropdownGroup("Tracked", invocations)

    withToolbarFixture(extraActions = listOf(trackedGroup, createCommentAction())) { toolbar, scheduler, disposable ->
      val extractButton = findButton(toolbar, "Extract")
      val commentButton = findButton(toolbar, "Comment")
      val trackedButton = findButton(toolbar, "Tracked")

      val openPopup = FakePopup(disposable)
      withContext(Dispatchers.EDT) {
        toolbar.attachPopupToButton(extractButton, openPopup.popup)
        openPopup.fireBeforeShown()
      }

      // Hovering over a non-popup button closes the menu.
      dispatchHover(commentButton, MouseEvent.MOUSE_ENTERED)
      advanceHoverTime(scheduler, 300)
      assertThat(openPopup.cancelled.get()).isTrue()

      // With no open menu, hovering over a popup group button opens its menu at the 300ms threshold, not at 299ms.
      dispatchHover(commentButton, MouseEvent.MOUSE_EXITED)
      dispatchHover(trackedButton, MouseEvent.MOUSE_ENTERED)
      advanceHoverTime(scheduler, 299)
      assertThat(invocations.get()).isEqualTo(0)
      advanceHoverTime(scheduler, 1)
      assertThat(invocations.get()).isEqualTo(1)
    }
  }

  @Test
  fun `hovering over sibling popup group button switches menu after 40ms`(): Unit = timeoutRunBlocking {
    val extractInvocations = AtomicInteger(0)
    val surroundInvocations = AtomicInteger(0)
    val trackedExtractGroup = createTrackedDropdownGroup("TrackedExtract", extractInvocations)
    val surroundGroup = createTrackedDropdownGroup("Surround", surroundInvocations)

    withToolbarFixture(extraActions = listOf(trackedExtractGroup, surroundGroup)) { toolbar, scheduler, disposable ->
      val extractButton = findButton(toolbar, "TrackedExtract")
      val surroundButton = findButton(toolbar, "Surround")

      val openPopup = FakePopup(disposable)
      withContext(Dispatchers.EDT) {
        toolbar.attachPopupToButton(extractButton, openPopup.popup)
        openPopup.fireBeforeShown()
      }

      // Hovering over the already-selected button should not re-click or cancel its popup.
      dispatchHover(extractButton, MouseEvent.MOUSE_ENTERED)
      advanceHoverTime(scheduler, 500)
      assertThat(extractInvocations.get()).isEqualTo(0)
      assertThat(openPopup.cancelled.get()).isFalse()

      // Hovering over a sibling popup-group button triggers exactly at the 40ms threshold, not before.
      dispatchHover(extractButton, MouseEvent.MOUSE_EXITED)
      dispatchHover(surroundButton, MouseEvent.MOUSE_ENTERED)
      advanceHoverTime(scheduler, 39)
      assertThat(surroundInvocations.get()).isEqualTo(0)
      advanceHoverTime(scheduler, 1)
      assertThat(surroundInvocations.get()).isEqualTo(1)
    }
  }

  @Test
  fun `hovering over non-popup button cancels active popup at 300ms threshold unless exited early`(): Unit = timeoutRunBlocking {
    withToolbarFixture(extraActions = listOf(createCommentAction())) { toolbar, scheduler, disposable ->
      val extractButton = findButton(toolbar, "Extract")
      val commentButton = findButton(toolbar, "Comment")

      val openPopup = FakePopup(disposable)
      withContext(Dispatchers.EDT) {
        toolbar.attachPopupToButton(extractButton, openPopup.popup)
        openPopup.fireBeforeShown()
      }

      // Exiting a non-popup button at 299ms must cancel the pending hover job without closing the popup.
      dispatchHover(commentButton, MouseEvent.MOUSE_ENTERED)
      advanceHoverTime(scheduler, 299)
      dispatchHover(commentButton, MouseEvent.MOUSE_EXITED)
      advanceHoverTime(scheduler, 300)
      assertThat(openPopup.cancelled.get()).isFalse()

      // Staying hovered over a non-popup button cancels the active popup at the 300ms threshold, not at 299ms.
      dispatchHover(commentButton, MouseEvent.MOUSE_ENTERED)
      advanceHoverTime(scheduler, 299)
      assertThat(openPopup.cancelled.get()).isFalse()
      advanceHoverTime(scheduler, 1)
      assertThat(openPopup.cancelled.get()).isTrue()
    }
  }

  private fun createTrackedDropdownGroup(title: String, invocations: AtomicInteger): DefaultActionGroup {
    val group = object : DefaultActionGroup(title, true), CustomComponentAction {
      override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

      override fun createCustomComponent(presentation: Presentation, place: String): JComponent {
        return object : ActionButtonWithText(this, presentation, place, ActionToolbar.DEFAULT_MINIMUM_BUTTON_SIZE) {
          override fun actionPerformed(event: AnActionEvent) {
            invocations.incrementAndGet()
          }
        }
      }
    }
    group.add(object : AnAction("$title Child") {
      override fun actionPerformed(e: AnActionEvent) {}
    })
    return group
  }

  private fun createCommentAction(): AnAction {
    return object : AnAction("Comment") {
      override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

      override fun actionPerformed(e: AnActionEvent) {}
    }
  }

  private suspend fun withToolbarFixture(
    extraActions: List<AnAction> = emptyList(),
    block: suspend (CodeFloatingToolbar, TestCoroutineScheduler, Disposable) -> Unit,
  ): Unit = coroutineScope {
    val testDisposable = Disposer.newDisposable("CodeFloatingToolbarTest")
    val scheduler = TestCoroutineScheduler()
    // As in production, the toolbar coroutines do not run inside the EDT events that resume them.
    val toolbarScope = childScope("CodeFloatingToolbar", StandardTestDispatcher(scheduler))
    try {
      // The fixture makes the hint manager see the shown hint as visible, because the hint popup does not show in a headless run.
      EditorHintFixture(testDisposable)
      val actionGroupId = "Test.Floating.CodeToolbar"
      val extractGroup = RefactorDropdownActionGroup().apply {
        isPopup = true
        templatePresentation.text = "Extract"
        add(object : AnAction("Extract Method") {
          override fun actionPerformed(e: AnActionEvent) {}
        })
      }
      val toolbarGroup = DefaultActionGroup().apply {
        add(extractGroup)
        extraActions.forEach(::add)
      }
      val actionManager = ActionManager.getInstance()
      actionManager.registerAction(actionGroupId, toolbarGroup)
      Disposer.register(testDisposable) { actionManager.unregisterAction(actionGroupId) }

      val bean = FloatingToolbarLanguageBean().apply {
        language = FileTypes.PLAIN_TEXT.language.id
        actionGroup = actionGroupId
        hideIntentionsGroup = true
        hideConfigurationsGroup = true
        setPluginDescriptor(DefaultPluginDescriptor(PluginId.getId("com.intellij"), CodeFloatingToolbarTest::class.java.classLoader))
      }
      val epName = ExtensionPointName.create<FloatingToolbarLanguageBean>("com.intellij.lang.floatingToolbar")
      ExtensionTestUtil.maskExtensions(epName, listOf(bean), testDisposable)

      val project = projectFixture.get()
      val toolbar = withContext(Dispatchers.EDT) {
        val psiFile = PsiFileFactory.getInstance(project).createFileFromText("sample.txt", FileTypes.PLAIN_TEXT, "hello world")
        val document = checkNotNull(psiFile.viewProvider.document)
        val editor = EditorFactory.getInstance().createEditor(document, project, FileTypes.PLAIN_TEXT, false)
        Disposer.register(testDisposable) { EditorFactory.getInstance().releaseEditor(editor) }
        editor.selectionModel.setSelection(0, 5)
        editor.caretModel.moveToOffset(5)
        CodeFloatingToolbar(editor, toolbarScope).also {
          Disposer.register(testDisposable, it)
        }
      }
      showToolbar(toolbar, scheduler)

      block(toolbar, scheduler, testDisposable)
    }
    finally {
      withContext(NonCancellable) {
        withContext(Dispatchers.EDT) {
          PopupDispatcher.getInstance().close()
          Disposer.dispose(testDisposable)
        }
      }
      toolbarScope.cancel()
      // The cancelled toolbar coroutines complete only when the scheduler runs them.
      scheduler.advanceUntilIdle()
    }
  }

  /**
   * Shows [toolbar] and marks its hint as showing, because the hint popup does not show in a headless run.
   */
  private suspend fun showToolbar(toolbar: CodeFloatingToolbar, scheduler: TestCoroutineScheduler) {
    val shown = CompletableDeferred<Unit>()
    withContext(Dispatchers.EDT) {
      toolbar.show { shown.complete(Unit) }
    }
    scheduler.runCurrent()
    shown.await()
    withContext(Dispatchers.EDT) {
      val hintComponent = checkNotNull(toolbar.hintComponent) { "CodeFloatingToolbar must show its hint for the selection" }
      ComponentUtil.forceMarkAsShowing(hintComponent, true)
    }
  }

  /**
   * Opens and closes a toolbar menu of [button], so that the hover can open a menu.
   */
  private suspend fun openAndCloseMenu(toolbar: CodeFloatingToolbar, button: ActionButton, parentDisposable: Disposable) {
    val popup = FakePopup(parentDisposable)
    withContext(Dispatchers.EDT) {
      toolbar.attachPopupToButton(button, popup.popup)
      popup.fireBeforeShown()
      popup.popup.cancel()
    }
  }

  private suspend fun findButton(toolbar: CodeFloatingToolbar, text: String): ActionButton {
    return withContext(Dispatchers.EDT) {
      val hintComponent = checkNotNull(toolbar.hintComponent) { "Expected CodeFloatingToolbar hintComponent to be created" }
      UIUtil.findComponentsOfType(hintComponent, ActionButton::class.java).first { it.presentation.text == text }
    }
  }

  private suspend fun dispatchHover(button: ActionButton, eventId: Int) {
    withContext(Dispatchers.EDT) {
      button.dispatchEvent(MouseEvent(button, eventId, System.currentTimeMillis(), 0, 5, 5, 0, false))
    }
  }

  /**
   * Runs the hover jobs that are due in [ms] of virtual time, then waits until the EDT runs the blocks that they dispatched.
   */
  private suspend fun advanceHoverTime(scheduler: TestCoroutineScheduler, ms: Long) {
    scheduler.advanceTimeBy(ms)
    scheduler.runCurrent()
    withContext(Dispatchers.EDT) {}
  }

  private class FakePopup(parentDisposable: Disposable) {
    private val listeners = CopyOnWriteArrayList<JBPopupListener>()
    private val content = JPanel()
    val cancelled = AtomicBoolean(false)

    val popup: JBPopup = Proxy.newProxyInstance(JBPopup::class.java.classLoader, arrayOf(JBPopup::class.java)) { proxy, method, args ->
      when (method.name) {
        "equals" -> proxy === args?.get(0)
        "hashCode" -> System.identityHashCode(proxy)
        "toString" -> "FakeJBPopup"
        "addListener" -> {
          listeners.add(args[0] as JBPopupListener)
          Unit
        }
        "getContent" -> content
        "getSize" -> Dimension(100, 100)
        "isDisposed" -> cancelled.get()
        "isVisible" -> !cancelled.get()
        "cancel" -> Disposer.dispose(proxy as JBPopup)
        "dispose" -> {
          if (cancelled.compareAndSet(false, true)) {
            val event = LightweightWindowEvent(proxy as JBPopup, false)
            listeners.forEach { it.onClosed(event) }
          }
          Unit
        }
        else -> when (method.returnType) {
          Boolean::class.java -> false
          Int::class.java -> 0
          else -> null
        }
      }
    } as JBPopup

    init {
      Disposer.register(parentDisposable, popup)
    }

    fun fireBeforeShown() {
      val event = LightweightWindowEvent(popup)
      listeners.forEach { it.beforeShown(event) }
    }
  }
}
