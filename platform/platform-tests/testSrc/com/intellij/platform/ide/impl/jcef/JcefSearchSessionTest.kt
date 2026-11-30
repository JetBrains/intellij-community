// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.impl.jcef

import com.intellij.idea.TestFor
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.cef.browser.CefBrowser
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import javax.swing.JPanel

@TestApplication
class JcefSearchSessionTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val browser = FakeBrowser()

  @Test
  fun `the page finds a typed query`(): Unit = timeoutRunBlocking {
    val session = JcefSearchSession.create(projectFixture.get(), browser.cefBrowser, JPanel())
    withContext(Dispatchers.EDT) {
      session.showSearchBar()
      session.component.searchTextComponent.text = "alpha"
    }
    waitUntil("The page did not get the query") { "find alpha forward" in browser.calls }
  }

  @Test
  @TestFor(issues = ["IJPL-263048"])
  fun `a typed query replaces the previous query when the search bar opens again`(): Unit = timeoutRunBlocking {
    val session = JcefSearchSession.create(projectFixture.get(), browser.cefBrowser, JPanel())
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

  @Test
  fun `close hides the search bar and stops the search in the page`(): Unit = timeoutRunBlocking {
    val session = JcefSearchSession.create(projectFixture.get(), browser.cefBrowser, JPanel())
    val visible = withContext(Dispatchers.EDT) {
      session.showSearchBar()
      session.close()
      session.component.isVisible
    }
    assertThat(visible).isFalse()
    assertThat(browser.calls).contains("stopFinding")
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
