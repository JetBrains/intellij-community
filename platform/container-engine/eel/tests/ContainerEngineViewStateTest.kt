// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.util.xmlb.XmlSerializer
import org.jdom.Element
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class ContainerEngineViewStateTest {
  private val docker = EngineProviderId("docker")
  private val podman = EngineProviderId("podman")

  @Test
  fun `a new state hides no engine`() {
    assertEquals(emptySet<EngineProviderId>(), ContainerEngineViewState().hiddenEngines.value)
  }

  @Test
  fun `hide and show change the set of the flow`() {
    val state = ContainerEngineViewState()

    state.setHidden(podman, true)
    state.setHidden(docker, true)
    assertEquals(setOf(docker, podman), state.hiddenEngines.value)

    state.setHidden(podman, false)
    assertEquals(setOf(docker), state.hiddenEngines.value)
  }

  @Test
  fun `a repeated change gives the same set`() {
    val state = ContainerEngineViewState()
    state.setHidden(docker, true)
    val hidden = state.hiddenEngines.value

    state.setHidden(docker, true)
    state.setHidden(podman, false)

    assertSame(hidden, state.hiddenEngines.value)
  }

  @Test
  fun `the saved state keeps the hidden engines in the order of their IDs`() {
    val state = ContainerEngineViewState()
    state.setHidden(podman, true)
    state.setHidden(docker, true)

    assertEquals(listOf("docker", "podman"), state.state.hiddenEngines)
  }

  @Test
  fun `the XML form of the state loads again`() {
    val saved = ContainerEngineViewState()
    saved.setHidden(podman, true)
    val element: Element = XmlSerializer.serialize(saved.state)

    val loaded = ContainerEngineViewState()
    loaded.loadState(XmlSerializer.deserialize(element, ContainerEngineViewStateData::class.java))

    assertEquals(setOf(podman), loaded.hiddenEngines.value)
  }

  @Test
  fun `a reload without the component gives an empty set`() {
    val state = ContainerEngineViewState()
    state.setHidden(docker, true)

    state.noStateLoaded()

    assertEquals(emptySet<EngineProviderId>(), state.hiddenEngines.value)
    assertEquals(emptyList<String>(), state.state.hiddenEngines)
  }

  @Test
  fun `loading a state replaces the set and skips an empty ID`() {
    val state = ContainerEngineViewState()
    state.setHidden(docker, true)

    state.loadState(ContainerEngineViewStateData(hiddenEngines = listOf("", "podman")))

    assertEquals(setOf(podman), state.hiddenEngines.value)
  }
}
