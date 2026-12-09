// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.application.EDT
import com.intellij.platform.containerEngine.EngineConnectionKey
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.ComponentUtil
import com.intellij.ui.components.OnOffButton
import com.intellij.util.ui.withForcedRespectIsShowingClientProperty
import com.intellij.util.ui.withShowingChanged
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Component
import java.awt.Container
import javax.swing.JPanel
import kotlin.time.Duration.Companion.seconds

/** The toolbar action of the "Containers" tab: the row of switches, built without a window. */
@TestApplication
class ContainerEngineToggleActionTest {
  private val docker = EngineProviderId("docker")
  private val podman = EngineProviderId("podman")

  private fun status(provider: EngineProviderId, name: String) =
    ContainerConnectionStatus(provider, EngineConnectionKey("$name-1"), name, 0, null, engineName = name)

  private var statuses = listOf(status(docker, "Docker"))
  private val hidden = MutableStateFlow<Set<EngineProviderId>>(emptySet())
  private val calls = mutableListOf<Pair<EngineProviderId, Boolean>>()

  private fun component(statusChanges: Flow<Unit> = emptyFlow()): EngineToggleToolbarComponent {
    val action = ContainerEngineToggleAction(
      statuses = { statuses },
      statusChanges = statusChanges,
      hiddenEngines = hidden,
      setHidden = { id, isHidden -> calls += id to isHidden },
    )
    return action.createCustomComponent(Presentation(), "test") as EngineToggleToolbarComponent
  }

  private fun switches(root: Container): List<OnOffButton> =
    root.components.flatMap { child: Component ->
      listOfNotNull(child as? OnOffButton) + ((child as? Container)?.let { switches(it) } ?: emptyList())
    }

  @Test
  fun `the row is hidden with one shown engine`() {
    assertFalse(component().isRowVisible)
  }

  @Test
  fun `the row shows with two engines`() {
    statuses = listOf(status(docker, "Docker"), status(podman, "Podman"))

    val component = component()

    assertTrue(component.isRowVisible)
    assertEquals(2, switches(component).size)
  }

  @Test
  fun `the row follows the live statuses and the live hidden set`() {
    val component = component()
    assertFalse(component.isRowVisible)

    statuses = listOf(status(docker, "Docker"), status(podman, "Podman"))
    component.update()
    assertTrue(component.isRowVisible)

    statuses = listOf(status(docker, "Docker"))
    component.update()
    assertFalse(component.isRowVisible)

    hidden.value = setOf(docker)
    component.update()
    assertTrue(component.isRowVisible)
    assertEquals(listOf(false), switches(component).map { it.isSelected })
  }

  @Test
  fun `a click on a switch calls setHidden with the engine and the new hidden state`() {
    statuses = listOf(status(docker, "Docker"), status(podman, "Podman"))
    val switches = switches(component())

    switches[1].doClick()
    assertEquals(listOf(podman to true), calls)
    switches[1].doClick()
    assertEquals(listOf(podman to true, podman to false), calls)
  }

  @Test
  fun `the collector updates the row when the statuses and the hidden set change after the component exists`() = runBlocking {
    val statusChanges = MutableSharedFlow<Unit>()
    val component = component(statusChanges)
    assertFalse(component.isRowVisible)
    val follow = launch(Dispatchers.Unconfined) { component.follow() }

    statuses = listOf(status(docker, "Docker"), status(podman, "Podman"))
    statusChanges.emit(Unit)
    assertTrue(component.isRowVisible)
    assertEquals(2, switches(component).size)

    statuses = listOf(status(docker, "Docker"))
    statusChanges.emit(Unit)
    assertFalse(component.isRowVisible)

    hidden.value = setOf(docker)
    assertTrue(component.isRowVisible)
    assertEquals(listOf(false), switches(component).map { it.isSelected })
    follow.cancel()
  }

  @Test
  fun `a component on a showing window follows the statuses, also after its row was hidden`(): Unit = timeoutRunBlocking {
    withForcedRespectIsShowingClientProperty {
      withContext(Dispatchers.EDT) {
        val statusChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val window = JPanel()
        ComponentUtil.forceMarkAsShowing(window, true)
        val shown = component(statusChanges)
        withShowingChanged { window.add(shown) }
        // A window without a peer does not call addNotify of its children.
        shown.addNotify()
        withTimeout(30.seconds) { statusChanges.subscriptionCount.first { it >= 1 } }
        // The first listing of a new dialog has no status, so the row is hidden at the start.
        assertFalse(shown.isRowVisible)
        // The component itself stays visible, so the collection of the live state continues.
        assertTrue(shown.isVisible)

        suspend fun change(newStatuses: List<ContainerConnectionStatus>, isRowVisible: Boolean) {
          statuses = newStatuses
          assertTrue(statusChanges.tryEmit(Unit))
          withTimeout(30.seconds) { while (shown.isRowVisible != isRowVisible) delay(10) }
          assertTrue(shown.isVisible)
        }
        change(listOf(status(docker, "Docker"), status(podman, "Podman")), isRowVisible = true)
        change(listOf(status(docker, "Docker")), isRowVisible = false)
        change(listOf(status(docker, "Docker"), status(podman, "Podman")), isRowVisible = true)
      }
    }
  }
}
