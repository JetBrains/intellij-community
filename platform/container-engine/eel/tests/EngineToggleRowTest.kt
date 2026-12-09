// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.platform.containerEngine.EngineConnectionKey
import com.intellij.platform.containerEngine.EngineProviderId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Component
import java.awt.Container
import javax.swing.JLabel
import javax.swing.JToggleButton

/** The rules of the engine switches and the row of the switches, built without a window. */
class EngineToggleRowTest {
  private val docker = EngineProviderId("docker")
  private val podman = EngineProviderId("podman")

  private var toggles = listOf(EngineToggle(docker, "Docker", isShown = true), EngineToggle(podman, "Podman", isShown = false))
  private val calls = mutableListOf<Pair<EngineProviderId, Boolean>>()

  private fun row() = createEngineToggleRow({ toggles }, { id, shown -> calls += id to shown })

  private fun <T : Component> find(root: Container, type: Class<T>): List<T> =
    root.components.flatMap { child ->
      listOfNotNull(if (type.isInstance(child)) type.cast(child) else null) + ((child as? Container)?.let { find(it, type) } ?: emptyList())
    }

  private val dockerNamed = ContainerConnectionStatus(
    docker, EngineConnectionKey("docker-1"), "Docker \u00B7 desktop-linux", 1, null, engineName = "Docker", context = "desktop-linux",
  )
  private val podmanNamed = ContainerConnectionStatus(
    podman, EngineConnectionKey("podman-1"), "Podman \u00B7 machine", 0, null, engineName = "Podman", context = "machine",
  )
  private val dockerHidden = dockerNamed.copy(runningContainers = 0, isHidden = true)

  @Test
  fun `the toggles follow the statuses, one for each engine with a CLI, hidden ones included`() {
    assertEquals(
      listOf(
        EngineToggle(docker, "Docker", isShown = false, context = "desktop-linux"),
        EngineToggle(podman, "Podman", isShown = true, context = "machine"),
      ),
      engineToggles(listOf(dockerHidden, podmanNamed)),
    )
    assertEquals(emptyList<EngineToggle>(), engineToggles(emptyList()))
  }

  @Test
  fun `a status without a context gives a toggle without a context`() {
    val native = ContainerConnectionStatus(podman, EngineConnectionKey("local"), "Podman", 0, null, engineName = "Podman")

    assertEquals(listOf(null), engineToggles(listOf(native)).map { it.context })
  }

  @Test
  fun `two statuses of one provider give one toggle`() {
    val second = dockerNamed.copy(connectionKey = EngineConnectionKey("other"))

    assertEquals(listOf(docker), engineToggles(listOf(dockerNamed, second)).map { it.providerId })
  }

  @Test
  fun `the live hidden set replaces the hidden state of the statuses`() {
    assertEquals(
      listOf(
        EngineToggle(docker, "Docker", isShown = false, context = "desktop-linux"),
        EngineToggle(podman, "Podman", isShown = true, context = "machine"),
      ),
      liveEngineToggles(listOf(dockerNamed, podmanNamed), setOf(docker)),
    )
    assertEquals(listOf(true, true), liveEngineToggles(listOf(dockerHidden, podmanNamed), emptySet()).map { it.isShown })
  }

  @Test
  fun `the row of toggles shows only for two or more engines`() {
    assertFalse(showsEngineToggles(emptyList()))
    assertFalse(showsEngineToggles(engineToggles(listOf(dockerNamed))))
    assertTrue(showsEngineToggles(engineToggles(listOf(dockerNamed, podmanNamed))))
    assertTrue(showsEngineToggles(engineToggles(listOf(dockerHidden, podmanNamed.copy(isHidden = true)))))
    // A hidden engine keeps its switch, so the user can show it again.
    assertTrue(showsEngineToggles(engineToggles(listOf(dockerHidden))))
  }

  @Test
  fun `the toggle of an engine reads the live value and sets the engine`() {
    val live = mutableListOf(EngineToggle(docker, "Docker", isShown = true), EngineToggle(podman, "Podman", isShown = false))
    val recorded = mutableListOf<Pair<EngineProviderId, Boolean>>()
    val dockerBinding = EngineToggleBinding(docker, { live.toList() }, { id, shown -> recorded += id to shown })
    val podmanBinding = EngineToggleBinding(podman, { live.toList() }, { id, shown -> recorded += id to shown })

    assertTrue(dockerBinding.isSelected())
    assertFalse(podmanBinding.isSelected())
    live.replaceAll { it.copy(isShown = !it.isShown) }
    assertFalse(dockerBinding.isSelected())
    assertTrue(podmanBinding.isSelected())
    dockerBinding.select(true)
    podmanBinding.select(false)
    assertEquals(listOf(docker to true, podman to false), recorded)
    live.clear()
    assertFalse(dockerBinding.isSelected())
  }

  @Test
  fun `the row has one labeled switch for each engine, selected as the engine is shown`() {
    val row = row()

    val switches = find(row, JToggleButton::class.java)
    assertEquals(listOf("Docker", "Podman"), find(row, JLabel::class.java).map { it.text })
    assertEquals(listOf("Docker", "Podman"), switches.map { it.accessibleContext.accessibleName })
    assertEquals(listOf(true, false), switches.map { it.isSelected })
    assertEquals(switches, find(row, JLabel::class.java).map { it.labelFor })
    assertTrue(switches.all { it.isFocusable })
  }

  @Test
  fun `the label and the switch show the context as the tooltip, and no tooltip without a context`() {
    toggles = listOf(
      EngineToggle(docker, "Docker", isShown = true, context = "desktop-linux"),
      EngineToggle(podman, "Podman", isShown = true),
    )
    val row = row()

    assertEquals(listOf("desktop-linux", null), find(row, JLabel::class.java).map { it.toolTipText })
    assertEquals(listOf("desktop-linux", null), find(row, JToggleButton::class.java).map { it.toolTipText })

    toggles = listOf(
      EngineToggle(docker, "Docker", isShown = true, context = "colima"),
      EngineToggle(podman, "Podman", isShown = true, context = " "),
    )
    updateEngineToggleRow(row)
    assertEquals(listOf("colima", null), find(row, JLabel::class.java).map { it.toolTipText })
    assertEquals(listOf("colima", null), find(row, JToggleButton::class.java).map { it.toolTipText })
  }

  @Test
  fun `a click on a switch calls setShown, and an update calls nothing and follows the toggles`() {
    val row = row()
    val switches = find(row, JToggleButton::class.java)

    switches[1].doClick()
    assertEquals(listOf(podman to true), calls)

    toggles = toggles.map { it.copy(isShown = !it.isShown) }
    updateEngineToggleRow(row)
    assertEquals(listOf(false, true), find(row, JToggleButton::class.java).map { it.isSelected })
    assertEquals(1, calls.size)
  }

  @Test
  fun `an update keeps the switch of an engine that stays, and adds or removes a pair only for a changed engine`() {
    val row = row()
    val dockerSwitch = find(row, JToggleButton::class.java)[0]

    toggles = toggles.take(1)
    updateEngineToggleRow(row)
    assertSame(dockerSwitch, find(row, JToggleButton::class.java).single())

    toggles = listOf(EngineToggle(podman, "Podman", isShown = true)) + toggles
    updateEngineToggleRow(row)
    val switches = find(row, JToggleButton::class.java)
    assertEquals(listOf("Podman", "Docker"), switches.map { it.accessibleContext.accessibleName })
    assertSame(dockerSwitch, switches[1])
    assertFalse(switches.isEmpty())
  }
}
