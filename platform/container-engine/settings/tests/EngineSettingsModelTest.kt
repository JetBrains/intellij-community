// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings

import com.intellij.platform.containerEngine.ContainerOperations
import com.intellij.platform.containerEngine.EngineCandidate
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineProvider
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class EngineSettingsModelTest {
  private val docker = EngineProviderId("docker")
  private val podman = EngineProviderId("podman")

  private val desktop = EngineCandidate("Docker (desktop-linux)", docker, LocalEelDescriptor, mapOf("context" to "desktop-linux"))
  private val colima = EngineCandidate("Docker (colima)", docker, LocalEelDescriptor, mapOf("context" to "colima"))
  private val machine = EngineCandidate("Podman (machine)", podman, LocalEelDescriptor, mapOf("connection" to "machine"))

  @Test
  fun `the result of discovery becomes candidates and does not modify the page`(): Unit = timeoutRunBlocking {
    val model = EngineSettingsModel(EngineConnectionStore())
    val mutex = Mutex()
    coroutineScope {
      val discovery = EngineDiscovery(this) { listOf(FakeProvider(docker, desktop, colima), FakeProvider(podman, machine)) }
      discovery.start(LocalEelDescriptor) { environment, providerId, candidates ->
        mutex.withLock { model.onDiscovered(environment, providerId, candidates) }
      }
    }

    assertEquals(setOf(desktop, colima, machine), model.rows.map { (it as EngineRow.Detected).candidate }.toSet())
    assertFalse(model.isModified)
  }

  @Test
  fun `the discovery runs once for each environment, and a failed provider gives no candidates`(): Unit = timeoutRunBlocking {
    val model = EngineSettingsModel(EngineConnectionStore())
    val provider = FakeProvider(docker, desktop)
    val mutex = Mutex()
    coroutineScope {
      val discovery = EngineDiscovery(this) { listOf(provider, FailingProvider(podman)) }
      discovery.start(LocalEelDescriptor) { environment, providerId, candidates ->
        mutex.withLock { model.onDiscovered(environment, providerId, candidates) }
      }
      discovery.start(LocalEelDescriptor) { _, _, _ -> error("The second start must not run the discovery") }
    }

    assertEquals(1, provider.calls)
    assertEquals(listOf(EngineRow.Detected(desktop)), model.rows)
  }

  @Test
  fun `a candidate that equals a saved connection is hidden`() {
    val store = EngineConnectionStore()
    store.add("My Docker", docker, LocalEelDescriptor, desktop.parameters)
    val model = EngineSettingsModel(store)
    model.onDiscovered(LocalEelDescriptor, docker, listOf(desktop, colima))

    assertEquals(listOf("My Docker", colima.name), model.rows.map { it.name })
    assertFalse(model.isModified)
  }

  @Test
  fun `an added candidate becomes a draft in its place and apply saves it`() {
    val store = EngineConnectionStore()
    val model = EngineSettingsModel(store)
    model.onDiscovered(LocalEelDescriptor, docker, listOf(desktop, colima))

    val draftKey = model.adopt(EngineRowKey.Detected(desktop))!!
    assertTrue(model.isModified)
    val draft = model.rows.first() as EngineRow.Draft
    assertEquals(draftKey, draft.key)
    assertEquals(desktop, draft.candidate)
    assertEquals(EngineRow.Detected(colima), model.rows[1])

    val savedKeys = model.apply()
    val saved = store.connections.value.single()
    assertEquals(EngineRowKey.Saved(saved.id), savedKeys[draftKey])
    assertEquals(desktop.name, saved.name)
    assertEquals(desktop.providerId, saved.providerId)
    assertEquals(desktop.accessEnvironment, saved.accessEnvironment)
    assertEquals(desktop.parameters, saved.parameters)
    assertEquals(listOf(EngineRow.Saved(saved), EngineRow.Detected(colima)), model.rows)
    assertFalse(model.isModified)
  }

  @Test
  fun `reset returns an added candidate to the detected state and drops a manual draft`() {
    val model = EngineSettingsModel(EngineConnectionStore())
    model.onDiscovered(LocalEelDescriptor, docker, listOf(desktop))
    val adopted = model.adopt(EngineRowKey.Detected(desktop))!!
    model.setName(adopted, "Renamed")
    model.addDraft("Podman", podman, LocalEelDescriptor)
    assertEquals(2, model.rows.size)

    model.reset()
    assertEquals(listOf(EngineRow.Detected(desktop)), model.rows)
    assertFalse(model.isModified)
  }

  @Test
  fun `a rename of a saved connection keeps the id`() {
    val store = EngineConnectionStore()
    val original = store.add("Docker", docker, LocalEelDescriptor, desktop.parameters)
    val model = EngineSettingsModel(store)
    val key = EngineRowKey.Saved(original.id)

    model.setName(key, "Docker Desktop")
    assertTrue(model.isModified)
    model.setName(key, "Docker")
    assertFalse(model.isModified)
    model.setName(key, "Docker Desktop")
    model.apply()

    assertEquals(listOf(original.copy(name = "Docker Desktop")), store.connections.value)
    assertFalse(model.isModified)
  }

  @Test
  fun `a removal is written on apply only`() {
    val store = EngineConnectionStore()
    val connection = store.add("Docker", docker, LocalEelDescriptor, desktop.parameters)
    val model = EngineSettingsModel(store)
    model.onDiscovered(LocalEelDescriptor, docker, listOf(desktop))
    assertEquals(listOf(EngineRow.Saved(connection)), model.rows)

    assertTrue(model.remove(EngineRowKey.Saved(connection.id)))
    assertTrue(model.isModified)
    assertEquals(listOf(connection), store.connections.value)
    assertEquals(listOf(EngineRow.Detected(desktop)), model.rows)
    assertFalse(model.remove(EngineRowKey.Detected(desktop)))

    model.reset()
    assertEquals(listOf(EngineRow.Saved(connection)), model.rows)

    model.remove(EngineRowKey.Saved(connection.id))
    model.apply()
    assertEquals(emptyList<EngineConnection>(), store.connections.value)
    assertFalse(model.isModified)
  }

  @Test
  fun `two drafts can exist at once`() {
    val store = EngineConnectionStore()
    val model = EngineSettingsModel(store)
    val first = model.addDraft("Docker", docker, LocalEelDescriptor)
    val second = model.addDraft("Docker", docker, LocalEelDescriptor)
    model.setParameters(second, mapOf("context" to "colima"))
    model.setProvider(first, podman)
    model.setName(first, "Podman")

    assertEquals(listOf(first, second), model.rows.map { it.key })
    assertNull(model.firstInvalid())
    model.apply()

    assertEquals(listOf("Podman" to podman, "Docker" to docker), store.connections.value.map { it.name to it.providerId })
    assertEquals(listOf(emptyMap(), mapOf("context" to "colima")), store.connections.value.map { it.parameters })
  }

  @Test
  fun `a draft without a name is invalid`() {
    val model = EngineSettingsModel(EngineConnectionStore())
    val draft = model.addDraft("Docker", docker, LocalEelDescriptor)
    model.setName(draft, " ")
    assertEquals(draft, model.firstInvalid())
  }

  @Test
  fun `a removed added candidate is detected again`() {
    val model = EngineSettingsModel(EngineConnectionStore())
    model.onDiscovered(LocalEelDescriptor, docker, listOf(desktop))
    val draft = model.adopt(EngineRowKey.Detected(desktop))!!
    assertTrue(model.remove(draft))
    assertEquals(listOf(EngineRow.Detected(desktop)), model.rows)
    assertFalse(model.isModified)
  }

  @Test
  fun `the parameter form of Docker round trips`() {
    val keys = DockerParameterEditor.KEYS
    val automatic = keys.formOf(mapOf("context" to "desktop-linux", "host" to "unix:///var/run/docker.sock"))
    assertEquals(CliParameterForm(automatic = true, executable = "", selector = "desktop-linux"), automatic)

    val manual = automatic.copy(automatic = false, executable = "/usr/local/bin/docker", selector = "")
    val parameters = keys.parametersOf(manual, mapOf("context" to "desktop-linux", "host" to "unix:///var/run/docker.sock"))
    assertEquals(mapOf("executable" to "/usr/local/bin/docker", "host" to "unix:///var/run/docker.sock"), parameters)
    assertEquals(manual, keys.formOf(parameters))

    val back = keys.parametersOf(manual.copy(automatic = true), parameters)
    assertEquals(mapOf("host" to "unix:///var/run/docker.sock"), back)
    assertEquals(emptyMap<String, String>(), keys.parametersOf(CliParameterForm(automatic = false, executable = " ", selector = " "), emptyMap()))
  }

  @Test
  fun `the parameter form of Podman round trips`() {
    val keys = PodmanParameterEditor.KEYS
    val manual = keys.formOf(mapOf("executable" to "/opt/podman/bin/podman", "connection" to "podman-machine-default"))
    assertEquals(CliParameterForm(automatic = false, executable = "/opt/podman/bin/podman", selector = "podman-machine-default"), manual)
    assertEquals(mapOf("executable" to "/opt/podman/bin/podman", "connection" to "podman-machine-default"), keys.parametersOf(manual, emptyMap()))

    val automatic = manual.copy(automatic = true, selector = "")
    assertEquals(emptyMap<String, String>(), keys.parametersOf(automatic, mapOf("executable" to "/opt/podman/bin/podman")))
    assertEquals(CliParameterForm(automatic = true, executable = "", selector = ""), keys.formOf(emptyMap()))
  }

  private class FakeProvider(override val id: EngineProviderId, vararg val candidates: EngineCandidate) : EngineProvider {
    var calls = 0

    override val displayName: String get() = id.value

    override suspend fun discover(accessEnvironment: EelDescriptor): List<EngineCandidate> {
      calls++
      return candidates.filter { it.accessEnvironment == accessEnvironment }
    }

    override suspend fun operations(connection: EngineConnection): EngineResult<ContainerOperations> = EngineResult.Unsupported
  }

  private class FailingProvider(override val id: EngineProviderId) : EngineProvider {
    override val displayName: String get() = id.value

    override suspend fun discover(accessEnvironment: EelDescriptor): List<EngineCandidate> = throw IllegalStateException("no engine")

    override suspend fun operations(connection: EngineConnection): EngineResult<ContainerOperations> = EngineResult.Unsupported
  }
}
