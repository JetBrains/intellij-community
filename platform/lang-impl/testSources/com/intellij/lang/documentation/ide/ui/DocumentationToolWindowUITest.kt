// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.documentation.ide.ui

import com.intellij.lang.documentation.ide.impl.DocumentationBrowser
import com.intellij.model.Pointer
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.util.Disposer
import com.intellij.platform.backend.documentation.DocumentationLinkHandler
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.documentation.LinkResolveResult
import com.intellij.platform.backend.documentation.impl.documentationRequest
import com.intellij.platform.backend.presentation.TargetPresentation
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.content.ContentFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import javax.swing.JPanel
import kotlin.time.Duration.Companion.seconds

@TestApplication
class DocumentationToolWindowUITest {
  private val project = projectFixture()

  @Test
  fun `each page change refreshes the title actions`(): Unit = timeoutRunBlocking(timeout = 60.seconds) {
    val project = project.get()
    val linked = target("linked")
    val first = readAction { target("first").documentationRequest() }
    val other = readAction { target("other").documentationRequest() }
    val disposable = Disposer.newDisposable()
    val handler = object : DocumentationLinkHandler {
      override fun resolveLink(target: DocumentationTarget, url: String): LinkResolveResult? {
        return if (url == LINK) LinkResolveResult.resolvedTarget(linked) else null
      }
    }
    ExtensionTestUtil.maskExtensions(DocumentationLinkHandler.EP_NAME, listOf(handler), disposable)
    val refreshes = Channel<Boolean>(Channel.UNLIMITED)
    try {
      val browser = withContext(Dispatchers.EDT) {
        val browser = DocumentationBrowser.createBrowser(project, listOf(first))
        val ui = DocumentationUI(project, browser)
        val content = ContentFactory.getInstance().createContent(JPanel(), null, false)
        Disposer.register(disposable, content)
        DocumentationToolWindowUI(project, ui, content) {
          check(refreshes.trySend(browser.history.canBackward()).isSuccess)
        }
        browser
      }
      assertRefresh(refreshes, "the first page", canBackward = false)

      browser.handleLink(LINK)
      assertRefresh(refreshes, "a link click", canBackward = true)

      browser.resetBrowser(other)
      assertRefresh(refreshes, "a reset of the browser", canBackward = false)
    }
    finally {
      withContext(Dispatchers.EDT) {
        Disposer.dispose(disposable)
      }
    }
  }

  private suspend fun assertRefresh(refreshes: Channel<Boolean>, change: String, canBackward: Boolean) {
    val refreshed = withTimeoutOrNull(10.seconds) { refreshes.receive() }
                    ?: fail("The title actions were not refreshed after $change")
    assertEquals(canBackward, refreshed, "Back must report canBackward=$canBackward when the title actions refresh after $change")
  }

  private fun target(name: String): DocumentationTarget = object : DocumentationTarget {
    override fun createPointer() = Pointer.hardPointer(this)
    override fun computePresentation() = TargetPresentation.builder(name).presentation()
    override fun computeDocumentation() = null
  }

  private companion object {
    const val LINK = "psi_element://linked"
  }
}
