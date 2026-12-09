// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings

import com.intellij.configurationStore.deserialize
import com.intellij.configurationStore.serialize
import com.intellij.openapi.util.JDOMUtil
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class EngineCliPathStoreTest {
  private val docker = EngineProviderId("docker")
  private val podman = EngineProviderId("podman")

  @Test
  fun `a new store has no custom path`() {
    val store = EngineCliPathStore()
    assertEquals(emptyMap<EngineProviderId, String>(), store.customExecutables.value)
    assertEquals(emptyMap<String, String>(), store.state.executables)
  }

  @Test
  fun `a replace sets the paths, trims them and drops a blank path`() {
    val store = EngineCliPathStore()
    store.set(mapOf(docker to " /opt/docker ", podman to "/opt/podman"))
    assertEquals(mapOf(docker to "/opt/docker", podman to "/opt/podman"), store.customExecutables.value)

    store.set(mapOf(docker to "", podman to "/usr/bin/podman"))
    assertEquals(mapOf(podman to "/usr/bin/podman"), store.customExecutables.value)
    assertEquals(mapOf("podman" to "/usr/bin/podman"), store.state.executables)
  }

  @Test
  fun `the paths survive the round trip`() {
    val store = EngineCliPathStore()
    store.set(mapOf(docker to "C:\\Tools\\docker.exe", podman to "/opt/podman"))

    val element = serialize(store.state)!!
    val restored = EngineCliPathStore()
    restored.loadState(deserialize<EngineCliPathState>(JDOMUtil.load(JDOMUtil.write(element))))

    assertEquals(store.state, restored.state)
    assertEquals(store.customExecutables.value, restored.customExecutables.value)
  }

  @Test
  fun `a loaded entry without a provider or a path is not published`() {
    val store = EngineCliPathStore()
    store.loadState(EngineCliPathState(mapOf("" to "/x", "docker" to "  ", "podman" to "/opt/podman")))
    assertEquals(mapOf(podman to "/opt/podman"), store.customExecutables.value)
  }

  @Test
  fun `an empty state loads`() {
    val store = EngineCliPathStore()
    store.set(mapOf(docker to "/opt/docker"))
    store.loadState(EngineCliPathState())
    assertEquals(emptyMap<EngineProviderId, String>(), store.customExecutables.value)
  }

  @Test
  fun `a reload without the component gives an empty map`() {
    val store = EngineCliPathStore()
    store.set(mapOf(docker to "/opt/docker"))
    store.noStateLoaded()
    assertEquals(emptyMap<EngineProviderId, String>(), store.customExecutables.value)
    assertEquals(emptyMap<String, String>(), store.state.executables)
  }

  @Test
  fun `a quoted path is stored without the quotes`() {
    val store = EngineCliPathStore()
    store.set(mapOf(docker to " \"C:/Program Files/Docker/docker.exe\" "))
    assertEquals(mapOf(docker to "C:/Program Files/Docker/docker.exe"), store.customExecutables.value)

    store.loadState(EngineCliPathState(mapOf("podman" to "\"/opt/podman\"")))
    assertEquals(mapOf(podman to "/opt/podman"), store.customExecutables.value)
    assertEquals(mapOf("podman" to "/opt/podman"), store.state.executables)
  }

  @Test
  fun `a replace changes only the paths of the given providers`() {
    val store = EngineCliPathStore()
    val gone = EngineProviderId("gone")
    store.set(mapOf(gone to "/opt/gone", docker to "/opt/docker"))

    store.replaceCustomExecutables(setOf(docker, podman), mapOf(podman to "/opt/podman", gone to "/ignored"))

    assertEquals(mapOf(gone to "/opt/gone", podman to "/opt/podman"), store.customExecutables.value)
  }

  /** Replaces the paths of the providers in [executables]. A blank path removes the entry. */
  private fun EngineCliPathStore.set(executables: Map<EngineProviderId, String>) {
    replaceCustomExecutables(executables.keys, executables)
  }
}
