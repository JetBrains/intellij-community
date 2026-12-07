// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.frontend

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.UI
import com.intellij.openapi.extensions.ExtensionPoint
import com.intellij.openapi.ui.Splitter
import com.intellij.openapi.util.Disposer
import com.intellij.platform.containerEngine.settings.shared.AccessEnvironmentDto
import com.intellij.platform.containerEngine.settings.shared.EngineConnectionDto
import com.intellij.platform.containerEngine.settings.shared.EngineProviderDto
import com.intellij.platform.containerEngine.settings.shared.EngineSettingsStateDto
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.ui.components.JBList
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.coroutines.coroutineContext

private const val EP_NAME = "com.intellij.platform.containerEngine.settings.parameterEditor"

@TestApplication
class ContainerEnginesPageTest {
  @TestDisposable
  lateinit var disposable: Disposable

  private val local = AccessEnvironmentDto(null, "Local")
  private val docker = EngineProviderDto("docker", "Docker", "docker")
  private val first = saved("first")
  private val second = saved("second")

  /** The point has no extension, so a detail editor has no provider section and calls no API. */
  @BeforeEach
  fun registerParameterEditorPoint() {
    val area = ApplicationManager.getApplication().extensionArea
    if (!area.hasExtensionPoint(EP_NAME)) {
      area.registerExtensionPoint(EP_NAME, EngineParameterEditor::class.java.name, ExtensionPoint.Kind.INTERFACE, false)
      Disposer.register(disposable) { area.unregisterExtensionPoint(EP_NAME) }
    }
  }

  private fun saved(id: String) = EngineConnectionDto(id, "Docker ($id)", "docker", local, emptyMap())

  private fun state(connections: List<EngineConnectionDto>, providers: List<EngineProviderDto> = listOf(docker)) =
    EngineSettingsStateDto(providers, listOf(local), connections)

  private class Shown(val page: ContainerEnginesPage) {
    val splitter = page.component as Splitter
    val list: JBList<*> = UIUtil.findComponentOfType(splitter.firstComponent, JBList::class.java)!!
    val holder: DetailHolder = UIUtil.findComponentOfType(splitter.secondComponent, DetailHolder::class.java)!!

    val selectedIndex: Int get() = list.selectedIndex

    /** The lines of the placeholder, or null while the holder shows a detail editor. */
    val emptyLines: List<String>?
      get() = holder.emptyText?.wrappedFragmentsIterable?.map { it.toString() }
  }

  /**
   * Runs [block] with a scope for the page.
   * The page starts a child scope for each detail editor, and `timeoutRunBlocking` waits for it. So the scope ends after [block].
   */
  private suspend fun inPageScope(block: suspend (CoroutineScope) -> Unit) {
    val scope = CoroutineScope(coroutineContext + Job(coroutineContext.job))
    try {
      block(scope)
    }
    finally {
      scope.cancel()
    }
  }

  @Test
  fun `the default selection keeps the selected row, else takes the first row`() {
    val rows = listOf(EngineRow.Saved(first), EngineRow.Saved(second))
    assertEquals(EngineRowKey.Saved("first"), defaultSelection(rows, null))
    assertEquals(EngineRowKey.Saved("second"), defaultSelection(rows, EngineRowKey.Saved("second")))
    assertEquals(EngineRowKey.Saved("first"), defaultSelection(rows, EngineRowKey.Saved("gone")))
    assertNull(defaultSelection(emptyList(), null))
    assertNull(defaultSelection(emptyList(), EngineRowKey.Saved("gone")))
  }

  @Test
  fun `the page selects the first row after it shows the rows`(): Unit = timeoutRunBlocking {
    inPageScope { scope ->
      val result = withContext(Dispatchers.UI) {
        val shown = Shown(ContainerEnginesPage(scope))
        shown.page.showState(state(listOf(first, second)))
        listOf(shown.selectedIndex, if (shown.emptyLines == null) 1 else 0)
      }
      assertEquals(listOf(0, 1), result)
    }
  }

  @Test
  fun `the page selects nothing for an empty list`(): Unit = timeoutRunBlocking {
    inPageScope { scope ->
      val index = withContext(Dispatchers.UI) {
        val shown = Shown(ContainerEnginesPage(scope))
        shown.page.showState(state(emptyList()))
        shown.selectedIndex
      }
      assertEquals(-1, index)
    }
  }

  @Test
  fun `a new rebuild of the list keeps the selected row`(): Unit = timeoutRunBlocking {
    inPageScope { scope ->
      val index = withContext(Dispatchers.UI) {
        val shown = Shown(ContainerEnginesPage(scope))
        shown.page.showState(state(listOf(first, second)))
        shown.list.selectedIndex = 1
        shown.page.showState(state(listOf(first, second)))
        shown.selectedIndex
      }
      assertEquals(1, index)
    }
  }

  @Test
  fun `a cleared selection stays cleared until the list is rebuilt`(): Unit = timeoutRunBlocking {
    inPageScope { scope ->
      val result = withContext(Dispatchers.UI) {
        val shown = Shown(ContainerEnginesPage(scope))
        shown.page.showState(state(listOf(first, second)))
        shown.list.clearSelection()
        val cleared = shown.selectedIndex
        shown.page.showState(state(listOf(first, second)))
        listOf(cleared, shown.selectedIndex)
      }
      assertEquals(listOf(-1, 0), result)
    }
  }

  @Test
  fun `the placeholder has no text before the page knows its rows`(): Unit = timeoutRunBlocking {
    inPageScope { scope ->
      val lines = withContext(Dispatchers.UI) { Shown(ContainerEnginesPage(scope)).emptyLines }
      assertEquals(emptyList<String>(), lines)
    }
  }

  @Test
  fun `the placeholder has no text after a failed read`(): Unit = timeoutRunBlocking {
    inPageScope { scope ->
      val lines = withContext(Dispatchers.UI) {
        val shown = Shown(ContainerEnginesPage(scope))
        shown.page.showLoadFailure()
        shown.emptyLines
      }
      assertEquals(emptyList<String>(), lines)
    }
  }

  @Test
  fun `an empty list shows the text and the link when the page can add a connection`(): Unit = timeoutRunBlocking {
    inPageScope { scope ->
      val (withoutProviders, withProviders) = withContext(Dispatchers.UI) {
        val shown = Shown(ContainerEnginesPage(scope))
        shown.page.showState(state(emptyList(), providers = emptyList()))
        val withoutProviders = shown.emptyLines
        shown.page.showState(state(emptyList()))
        withoutProviders to shown.emptyLines
      }
      assertEquals(listOf("No engine connections added."), withoutProviders)
      assertEquals(2, withProviders?.size, "the lines: $withProviders")
      assertEquals("No engine connections added.", withProviders?.get(0))
      assertTrue(withProviders?.get(1)?.contains(0xA0.toChar()) == true, "the lines: $withProviders")
      assertTrue(withProviders?.get(1)?.startsWith("Add connection") == true, "the lines: $withProviders")
    }
  }

  @Test
  fun `rows without a selection show only the link`(): Unit = timeoutRunBlocking {
    inPageScope { scope ->
      val lines = withContext(Dispatchers.UI) {
        val shown = Shown(ContainerEnginesPage(scope))
        shown.page.showState(state(listOf(first, second)))
        shown.list.clearSelection()
        shown.emptyLines
      }
      assertEquals(1, lines?.size, "the lines: $lines")
      assertTrue(lines?.get(0)?.startsWith("Add connection") == true, "the lines: $lines")
    }
  }

  @Test
  fun `rows without a selection and without providers show no text`(): Unit = timeoutRunBlocking {
    inPageScope { scope ->
      val lines = withContext(Dispatchers.UI) {
        val shown = Shown(ContainerEnginesPage(scope))
        shown.page.showState(state(listOf(first, second), providers = emptyList()))
        shown.list.clearSelection()
        shown.emptyLines
      }
      assertEquals(emptyList<String>(), lines)
    }
  }

  @Test
  fun `the holder does not host the click handling of the placeholder`(): Unit = timeoutRunBlocking {
    inPageScope { scope ->
      val listeners = withContext(Dispatchers.UI) {
        val shown = Shown(ContainerEnginesPage(scope))
        shown.page.showState(state(emptyList()))
        shown.page.showState(state(listOf(first)))
        shown.holder.mouseMotionListeners.size + shown.holder.mouseListeners.size
      }
      assertEquals(0, listeners)
    }
  }

  @Test
  fun `the empty holder has a minimum width`(): Unit = timeoutRunBlocking {
    val minimum = withContext(Dispatchers.UI) { DetailScrollPane(DetailHolder()).minimumSize.width }
    assertTrue(minimum >= JBUI.scale(200), "minimum $minimum")
  }
}
