// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings

import com.intellij.configurationStore.deserialize
import com.intellij.configurationStore.serialize
import com.intellij.openapi.util.JDOMUtil
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineConnectionId
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.testFramework.junit5.eel.fixture.eelFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jdom.Element
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.UUID
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

@TestApplication
class EngineConnectionStoreTest {
  @Suppress("DEPRECATION")
  private val eel = eelFixture()

  private val docker = EngineProviderId("docker")

  @Test
  fun `add, rename and remove keep the id`() {
    val store = EngineConnectionStore()
    val added = store.add("Local Docker", docker, LocalEelDescriptor, mapOf("context" to "default"))
    assertEquals(listOf(added), store.connections.value)

    val renamed = added.copy(name = "Docker Desktop", parameters = mapOf("context" to "desktop-linux"))
    assertTrue(store.replace(renamed))
    assertEquals(listOf(renamed), store.connections.value)
    assertEquals(added.id, store.connections.value.single().id)

    assertTrue(store.remove(added.id))
    assertEquals(emptyList<EngineConnection>(), store.connections.value)
    assertFalse(store.remove(added.id))
    assertFalse(store.replace(renamed))
    assertEquals(emptyList<SavedEngineConnection>(), store.state.connections)
  }

  @Test
  fun `an add with the ID of a saved connection changes nothing`() {
    val store = EngineConnectionStore()
    val added = store.add("Local Docker", docker, LocalEelDescriptor, emptyMap())
    assertFalse(store.add(added.copy(name = "Other")))
    assertEquals(listOf(added), store.connections.value)
    assertEquals(listOf(added.toSaved()), store.state.connections)
  }

  @Test
  fun `two connections can share a name and an engine`() {
    val store = EngineConnectionStore()
    val first = store.add("Docker", docker, LocalEelDescriptor, mapOf("context" to "default"))
    val second = store.add("Docker", docker, LocalEelDescriptor, mapOf("context" to "default"))
    assertNotEquals(first.id, second.id)
    assertEquals(listOf(first, second), store.connections.value)

    assertTrue(store.remove(first.id))
    assertEquals(listOf(second), store.connections.value)
  }

  @Test
  fun `a local connection survives the round trip`() {
    val store = EngineConnectionStore()
    store.add("Local Docker", docker, LocalEelDescriptor, mapOf("context" to "default", "host" to "unix:///var/run/docker.sock"))
    store.add("Local Podman", EngineProviderId("podman"), LocalEelDescriptor, emptyMap())

    val restored = roundTrip(store)
    assertEquals(store.connections.value, restored.connections.value)
    assertEquals(store.state, restored.state)
  }

  @Test
  fun `a path-bound connection survives the round trip`() {
    val environment = eel.get().eelDescriptor
    val store = EngineConnectionStore()
    store.add("Docker in the environment", docker, environment, mapOf("context" to "default"))
    store.add("Local Docker", docker, LocalEelDescriptor, emptyMap())

    val restored = roundTrip(store)
    assertEquals(store.connections.value, restored.connections.value)
    assertEquals(environment, restored.connections.value.first().accessEnvironment)
  }

  @Test
  fun `an entry that does not resolve stays in the state and is absent from the connections`() {
    val notAnEnvironment = SavedEngineConnection("1", "Gone", "docker", "/no-such-environment", mapOf("context" to "default"))
    val notAPath = SavedEngineConnection("2", "Invalid", "docker", "bad\u0000path", emptyMap())
    val local = SavedEngineConnection("3", "Local", "docker", null, emptyMap())
    val store = EngineConnectionStore()
    store.loadState(EngineConnectionStoreState(listOf(notAnEnvironment, notAPath, local)))
    assertEquals(listOf(EngineConnectionId("3")), store.connections.value.map { it.id })

    val added = store.add("New", docker, LocalEelDescriptor, emptyMap())
    assertTrue(store.remove(EngineConnectionId("3")))

    assertEquals(listOf(notAnEnvironment, notAPath, added.toSaved()), store.state.connections)
    assertEquals(listOf(added), store.connections.value)
  }

  @Test
  fun `a descriptor without a root path is not saved`() {
    val store = EngineConnectionStore()
    val local = store.add("Local", docker, LocalEelDescriptor, emptyMap())
    assertThrows<IllegalArgumentException> { store.add("No root", docker, NoRootDescriptor, emptyMap()) }
    assertThrows<IllegalArgumentException> { store.replace(local.copy(accessEnvironment = NoRootDescriptor)) }
    assertEquals(listOf(local), store.connections.value)
    assertEquals(listOf(local.toSaved()), store.state.connections)
  }

  @Test
  fun `a save applies the removals, the replacements and the additions in one edit`() {
    val store = EngineConnectionStore()
    val first = store.add("Docker", docker, LocalEelDescriptor, emptyMap())
    val second = store.add("Podman", EngineProviderId("podman"), LocalEelDescriptor, emptyMap())
    val renamed = second.copy(name = "Podman machine")
    val third = EngineConnection(EngineConnectionId("3"), "Colima", docker, LocalEelDescriptor, mapOf("context" to "colima"))

    assertEquals(EngineConnectionSave.Saved, store.save(listOf(first.id, EngineConnectionId("no-such-id")), listOf(renamed), listOf(third)))
    assertEquals(listOf(renamed, third), store.connections.value)
    assertEquals(listOf(renamed.toSaved(), third.toSaved()), store.state.connections)
  }

  @Test
  fun `a refused save changes nothing`() {
    val store = EngineConnectionStore()
    val first = store.add("Docker", docker, LocalEelDescriptor, emptyMap())
    val before = store.state
    val missing = first.copy(id = EngineConnectionId("2"))
    val fresh = EngineConnection(EngineConnectionId("3"), "Colima", docker, LocalEelDescriptor, emptyMap())

    assertEquals(EngineConnectionSave.Missing(missing), store.save(listOf(first.id), listOf(missing), listOf(fresh)))
    assertEquals(EngineConnectionSave.Missing(first), store.save(listOf(first.id), listOf(first), emptyList()))
    assertEquals(EngineConnectionSave.DuplicateId(first), store.save(emptyList(), emptyList(), listOf(fresh, first)))
    assertThrows<IllegalArgumentException> { store.save(listOf(first.id), emptyList(), listOf(fresh.copy(accessEnvironment = NoRootDescriptor))) }
    assertEquals(before, store.state)
    assertEquals(listOf(first), store.connections.value)
  }

  @Test
  fun `the saved xml holds configuration only`() {
    val environment = eel.get().eelDescriptor
    val store = EngineConnectionStore()
    store.add("Docker in the environment", docker, environment, mapOf("context" to "default"))
    store.add("Local Docker", docker, LocalEelDescriptor, emptyMap())

    val element = serialize(store.state)!!
    val text = JDOMUtil.write(element)
    for (forbidden in listOf(environment.javaClass.name, environment.javaClass.simpleName, environment.name, "internalName", "machine")) {
      assertFalse(text.contains(forbidden), "The XML holds '$forbidden':\n$text")
    }
    val names = element.children.flatMap(::namesOf).toSet()
    assertEquals(setOf("connections", "connection", "id", "name", "providerId", "rootPath", "parameters", "parameter", "value"), names, text)
    val local = element.getChild("connections").children.last()
    assertEquals(null, local.getAttribute("rootPath"), text)
  }

  @Test
  fun `concurrent edits are all saved`() {
    val store = EngineConnectionStore()
    val start = CountDownLatch(1)
    val threads = (1..8).map { index ->
      thread {
        start.await()
        repeat(25) { store.add("Docker $index", docker, LocalEelDescriptor, emptyMap()) }
      }
    }
    start.countDown()
    threads.forEach { it.join() }
    assertEquals(200, store.state.connections.size)
    assertEquals(store.state.connections, store.connections.value.map { it.toSaved() })
  }

  /** Saves a new connection with a random UUID as its ID, and returns it. */
  private fun EngineConnectionStore.add(
    name: String,
    providerId: EngineProviderId,
    accessEnvironment: EelDescriptor,
    parameters: Map<String, String>,
  ): EngineConnection {
    val connection = EngineConnection(EngineConnectionId(UUID.randomUUID().toString()), name, providerId, accessEnvironment, parameters)
    assertTrue(add(connection))
    return connection
  }

  private fun namesOf(element: Element): List<String> =
    listOf(element.name) + element.attributes.map { it.name } + element.children.flatMap(::namesOf)

  private fun roundTrip(store: EngineConnectionStore): EngineConnectionStore {
    val element = serialize(store.state)!!
    val restored = EngineConnectionStore()
    restored.loadState(deserialize<EngineConnectionStoreState>(JDOMUtil.load(JDOMUtil.write(element))))
    return restored
  }

  private object NoRootDescriptor : EelDescriptor {
    override val name: String = "No root"
    override val osFamily: EelOsFamily = EelOsFamily.Posix
  }
}
