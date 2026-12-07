// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.impl.jcef

import com.intellij.idea.TestFor
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.EDT
import com.intellij.platform.util.coroutines.childScope
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.JBColor
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.cef.browser.CefBrowser
import org.junit.jupiter.api.Test
import java.awt.event.KeyEvent
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.KeyStroke

@TestApplication
class JcefSearchSessionTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val browser = FakeBrowser()

  @Test
  fun `the page finds a typed query`(): Unit = timeoutRunBlocking {
    withSession { session ->
      withContext(Dispatchers.EDT) {
        session.showSearchBar()
        session.component.searchTextComponent.text = "alpha"
      }
      waitUntil("The page did not get the query") { "find alpha forward" in browser.calls }
    }
  }

  @Test
  @TestFor(issues = ["IJPL-263048"])
  fun `a typed query replaces the previous query when the search bar opens again`(): Unit = timeoutRunBlocking {
    withSession { session ->
      val query = withContext(Dispatchers.EDT) {
        val field = session.component.searchTextComponent
        session.showSearchBar()
        field.text = "alpha"
        session.showSearchBar()
        field.replaceSelection("beta")
        field.text
      }
      assertThat(query).isEqualTo("beta")
    }
  }

  @Test
  fun `close hides the search bar and stops the search in the page`(): Unit = timeoutRunBlocking {
    withSession { session ->
      val visible = withContext(Dispatchers.EDT) {
        session.showSearchBar()
        session.close()
        session.component.isVisible
      }
      assertThat(visible).isFalse()
      assertThat(browser.calls).contains("stopFinding")
    }
  }

  @Test
  @TestFor(issues = ["IJPL-180211"])
  fun `the search field turns red and the navigation stops while the page has no match`(): Unit = timeoutRunBlocking {
    withSession(pageMatches = { query, _ -> query == "alpha" }) { session ->
      val field = session.component.searchTextComponent
      withContext(Dispatchers.EDT) {
        session.showSearchBar()
        field.text = "missing"
      }
      waitUntil("The search field did not show that the page has no match") {
        withContext(Dispatchers.EDT) { field.foreground == JBColor.namedColor("SearchField.errorForeground", JBColor.RED) }
      }
      assertThat(withContext(Dispatchers.EDT) { session.hasMatches() }).isFalse()

      withContext(Dispatchers.EDT) { field.text = "alpha" }
      waitUntil("The search field did not show that the page has a match") {
        withContext(Dispatchers.EDT) { field.foreground == UIUtil.getTextFieldForeground() }
      }
      assertThat(withContext(Dispatchers.EDT) { session.hasMatches() }).isTrue()
    }
  }

  @Test
  @TestFor(issues = ["IJPL-180518"])
  fun `escape in the page closes the search bar`(): Unit = timeoutRunBlocking {
    val page = JPanel()
    withSession(targetComponent = page) { session ->
      val (enabledWhenHidden, visibleAfterEscape) = withContext(Dispatchers.EDT) {
        val escape = ActionUtil.getActions(page).single { action ->
          action.shortcutSet.shortcuts.any { (it as? KeyboardShortcut)?.firstKeyStroke == KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0) }
        }
        val hiddenEvent = TestActionEvent.createTestEvent(escape)
        escape.update(hiddenEvent)
        session.showSearchBar()
        val shownEvent = TestActionEvent.createTestEvent(escape)
        escape.update(shownEvent)
        if (shownEvent.presentation.isEnabled) escape.actionPerformed(shownEvent)
        hiddenEvent.presentation.isEnabled to session.component.isVisible
      }
      assertThat(enabledWhenHidden).isFalse()
      assertThat(visibleAfterEscape).isFalse()
    }
  }

  private suspend fun withSession(
    targetComponent: JComponent = JPanel(),
    pageMatches: suspend (query: String, matchCase: Boolean) -> Boolean = { _, _ -> true },
    test: suspend (JcefSearchSession) -> Unit,
  ): Unit = coroutineScope {
    val sessionScope = childScope("JcefSearchSessionTest")
    try {
      test(JcefSearchSession.create(projectFixture.get(), browser.cefBrowser, targetComponent, sessionScope, pageMatches))
    }
    finally {
      sessionScope.cancel()
    }
  }
}

private class FakeBrowser {
  val calls: MutableList<String> = CopyOnWriteArrayList()

  val cefBrowser: CefBrowser = Proxy.newProxyInstance(
    CefBrowser::class.java.classLoader,
    arrayOf(CefBrowser::class.java),
  ) { proxy, method, args ->
    when (method.name) {
      "find" -> {
        calls.add("find ${args[0]} ${if (args[1] as Boolean) "forward" else "backward"}")
        null
      }
      "stopFinding" -> {
        calls.add("stopFinding")
        null
      }
      "equals" -> proxy === args[0]
      "hashCode" -> System.identityHashCode(proxy)
      "toString" -> "FakeBrowser"
      else -> throw UnsupportedOperationException(method.name)
    }
  } as CefBrowser
}
