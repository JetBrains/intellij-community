// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings

import com.intellij.platform.containerEngine.ContainerOperations
import com.intellij.platform.containerEngine.EngineCandidate
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineProvider
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelOsFamily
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
      discovery.startInto(model, mutex)
    }

    assertEquals(setOf(desktop, colima, machine), model.rows.map { (it as EngineRow.Detected).candidate }.toSet())
    assertFalse(model.isModified)
  }

  @Test
  fun `the discovery runs once for each environment, and a failed provider gives no candidates and a problem`(): Unit = timeoutRunBlocking {
    val model = EngineSettingsModel(EngineConnectionStore())
    val provider = FakeProvider(docker, desktop)
    val mutex = Mutex()
    coroutineScope {
      val discovery = EngineDiscovery(this) { listOf(provider, FailingProvider(podman)) }
      discovery.startInto(model, mutex)
      discovery.start(LocalEelDescriptor, { _, _ -> error("The second start must not start a provider") }) { _, _, _ ->
        error("The second start must not run the discovery")
      }
    }

    assertEquals(1, provider.calls)
    assertEquals(listOf(EngineRow.Detected(desktop)), model.rows)
    assertFalse(model.isDiscovering)
    assertEquals(listOf(DiscoveryProblem(LocalEelDescriptor, podman, failed(null, "no engine"))), model.discoveryProblems)
  }

  @Test
  fun `a running discovery is busy until its result comes`() {
    val model = EngineSettingsModel(EngineConnectionStore())
    model.onDiscoveryStarted(LocalEelDescriptor, docker)
    model.onDiscoveryStarted(LocalEelDescriptor, podman)
    assertTrue(model.isDiscovering)

    model.onDiscovered(LocalEelDescriptor, docker, EngineResult.Success(listOf(desktop)))
    assertTrue(model.isDiscovering)
    model.onDiscovered(LocalEelDescriptor, podman, EngineResult.Success(emptyList()))
    assertFalse(model.isDiscovering)
  }

  @Test
  fun `an absent executable gives its reason`() {
    val model = EngineSettingsModel(EngineConnectionStore())
    model.onDiscoveryStarted(LocalEelDescriptor, docker)
    model.onDiscovered(LocalEelDescriptor, docker, EngineResult.MissingPrerequisite("docker is not found in Local."))

    assertEquals(listOf(DiscoveryProblem(LocalEelDescriptor, docker, "docker is not found in Local.")), model.discoveryProblems)
    assertEquals(emptyList<EngineRow>(), model.rows)
    assertFalse(model.isDiscovering)
  }

  @Test
  fun `a tool that did not answer gives its reason`() {
    val model = EngineSettingsModel(EngineConnectionStore())
    val reason = "podman in Local did not answer in 20 seconds."
    model.onDiscovered(LocalEelDescriptor, podman, EngineResult.MissingPrerequisite(reason))
    assertEquals(listOf(DiscoveryProblem(LocalEelDescriptor, podman, reason)), model.discoveryProblems)
  }

  @Test
  fun `a failure gives the exit code and the first line of stderr`() {
    val model = EngineSettingsModel(EngineConnectionStore())
    model.onDiscovered(LocalEelDescriptor, docker, EngineResult.Failure(1, "\n  Error: the host is down  \nmore details\n"))
    assertEquals(listOf(failed(1, "Error: the host is down")), model.discoveryProblems.map { it.reason })
    assertEquals("The CLI failed (exit code 1): Error: the host is down", model.discoveryProblems.single().reason)

    model.onDiscovered(LocalEelDescriptor, docker, EngineResult.Failure(125, " \n"))
    assertEquals(ContainerEngineSettingsBundle.message("problem.cli.failed.exit.code", "125"), model.discoveryProblems.single().reason)
    model.onDiscovered(LocalEelDescriptor, docker, EngineResult.Failure(null, ""))
    assertEquals(ContainerEngineSettingsBundle.message("problem.cli.failed"), model.discoveryProblems.single().reason)
  }

  @Test
  fun `a success without candidates is not a problem`() {
    val model = EngineSettingsModel(EngineConnectionStore())
    model.onDiscoveryStarted(LocalEelDescriptor, docker)
    model.onDiscovered(LocalEelDescriptor, docker, EngineResult.Success(emptyList()))
    assertEquals(emptyList<DiscoveryProblem>(), model.discoveryProblems)
    assertEquals(emptyList<EngineRow>(), model.rows)
    assertFalse(model.isDiscovering)
  }

  @Test
  fun `a success after a failure clears the problem and shows the candidates`() {
    val model = EngineSettingsModel(EngineConnectionStore())
    model.onDiscovered(LocalEelDescriptor, docker, EngineResult.Failure(1, "Error"))
    assertEquals(1, model.discoveryProblems.size)

    model.onDiscovered(LocalEelDescriptor, docker, EngineResult.Success(listOf(desktop)))
    assertEquals(emptyList<DiscoveryProblem>(), model.discoveryProblems)
    assertEquals(listOf(EngineRow.Detected(desktop)), model.rows)
  }

  @Test
  fun `a failure after a success drops the candidates`() {
    val model = EngineSettingsModel(EngineConnectionStore())
    model.onDiscovered(LocalEelDescriptor, docker, EngineResult.Success(listOf(desktop)))
    model.onDiscovered(LocalEelDescriptor, docker, EngineResult.MissingPrerequisite("gone"))
    assertEquals(emptyList<EngineRow>(), model.rows)
    assertEquals(listOf("gone"), model.discoveryProblems.map { it.reason })
  }

  @Test
  fun `two providers with different outcomes`(): Unit = timeoutRunBlocking {
    val model = EngineSettingsModel(EngineConnectionStore())
    val mutex = Mutex()
    coroutineScope {
      val providers = listOf(
        FakeProvider(docker, EngineResult.Failure(1, "Cannot reach the host")),
        FakeProvider(podman, EngineResult.Success(listOf(machine))),
      )
      val discovery = EngineDiscovery(this) { providers }
      discovery.startInto(model, mutex)
    }

    assertEquals(listOf(DiscoveryProblem(LocalEelDescriptor, docker, failed(1, "Cannot reach the host"))), model.discoveryProblems)
    assertEquals(listOf(EngineRow.Detected(machine)), model.rows)
    assertFalse(model.isDiscovering)
  }

  @Test
  fun `the problems of two access environments stay apart`() {
    val model = EngineSettingsModel(EngineConnectionStore())
    val other = object : EelDescriptor {
      override val name: String = "other"
      override val osFamily: EelOsFamily = EelOsFamily.Posix
    }
    model.onDiscovered(LocalEelDescriptor, docker, EngineResult.MissingPrerequisite("local"))
    model.onDiscovered(other, docker, EngineResult.MissingPrerequisite("other"))
    model.onDiscovered(LocalEelDescriptor, docker, EngineResult.Success(emptyList()))
    assertEquals(listOf(DiscoveryProblem(other, docker, "other")), model.discoveryProblems)
  }

  @Test
  fun `a candidate that equals a saved connection is hidden`() {
    val store = EngineConnectionStore()
    store.add("My Docker", docker, LocalEelDescriptor, desktop.parameters)
    val model = EngineSettingsModel(store)
    model.onDiscovered(LocalEelDescriptor, docker, EngineResult.Success(listOf(desktop, colima)))

    assertEquals(listOf("My Docker", colima.name), model.rows.map { it.name })
    assertFalse(model.isModified)
  }

  @Test
  fun `an added candidate becomes a draft in its place and apply saves it`() {
    val store = EngineConnectionStore()
    val model = EngineSettingsModel(store)
    model.onDiscovered(LocalEelDescriptor, docker, EngineResult.Success(listOf(desktop, colima)))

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
    model.onDiscovered(LocalEelDescriptor, docker, EngineResult.Success(listOf(desktop)))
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
    model.onDiscovered(LocalEelDescriptor, docker, EngineResult.Success(listOf(desktop)))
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
    model.onDiscovered(LocalEelDescriptor, docker, EngineResult.Success(listOf(desktop)))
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

  /** Starts the discovery in the local environment and gives each event to [model]. The test runs in one thread. */
  private fun EngineDiscovery.startInto(model: EngineSettingsModel, mutex: Mutex) {
    start(LocalEelDescriptor, model::onDiscoveryStarted) { environment, providerId, result ->
      mutex.withLock { model.onDiscovered(environment, providerId, result) }
    }
  }

  private fun failed(exitCode: Int?, line: String): String =
    if (exitCode == null) ContainerEngineSettingsBundle.message("problem.cli.failed.output", line)
    else ContainerEngineSettingsBundle.message("problem.cli.failed.exit.code.output", exitCode.toString(), line)

  private class FakeProvider(override val id: EngineProviderId, val result: EngineResult<List<EngineCandidate>>) : EngineProvider {
    constructor(id: EngineProviderId, vararg candidates: EngineCandidate) : this(id, EngineResult.Success(candidates.toList()))

    var calls = 0

    override val displayName: String get() = id.value

    override suspend fun discover(accessEnvironment: EelDescriptor): EngineResult<List<EngineCandidate>> {
      calls++
      return result
    }

    override suspend fun operations(connection: EngineConnection): EngineResult<ContainerOperations> = EngineResult.Unsupported
  }

  private class FailingProvider(override val id: EngineProviderId) : EngineProvider {
    override val displayName: String get() = id.value

    override suspend fun discover(accessEnvironment: EelDescriptor): EngineResult<List<EngineCandidate>> =
      throw IllegalStateException("no engine")

    override suspend fun operations(connection: EngineConnection): EngineResult<ContainerOperations> = EngineResult.Unsupported
  }
}
