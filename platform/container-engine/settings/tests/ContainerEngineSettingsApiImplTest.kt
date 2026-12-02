// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings

import com.intellij.platform.containerEngine.ContainerOperations
import com.intellij.platform.containerEngine.EngineCandidate
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineConnectionId
import com.intellij.platform.containerEngine.EngineProvider
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.settings.shared.AccessEnvironmentDto
import com.intellij.platform.containerEngine.settings.shared.EngineCandidateDto
import com.intellij.platform.containerEngine.settings.shared.EngineConnectionChangesDto
import com.intellij.platform.containerEngine.settings.shared.EngineConnectionDto
import com.intellij.platform.containerEngine.settings.shared.EngineDiscoveryDto
import com.intellij.platform.containerEngine.settings.shared.EngineProblemDto
import com.intellij.platform.containerEngine.settings.shared.EngineProviderDto
import com.intellij.platform.containerEngine.settings.shared.EngineSaveProblemDto
import com.intellij.platform.containerEngine.settings.shared.EngineSaveResultDto
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.EelPathBoundDescriptor
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.testFramework.junit5.eel.fixture.eelFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

@TestApplication
class ContainerEngineSettingsApiImplTest {
  @Suppress("DEPRECATION")
  private val eel = eelFixture()

  private val docker = EngineProviderId("docker")
  private val podman = EngineProviderId("podman")
  private val local = AccessEnvironmentDto(null, LocalEelDescriptor.name)

  @Test
  fun `the state maps the local and a path-bound access environment and leaves out the others`(): Unit = timeoutRunBlocking {
    val environment = eel.get().eelDescriptor as EelPathBoundDescriptor
    val store = EngineConnectionStore()
    val api = api(store, environments = listOf(environment, NoRootDescriptor, LocalEelDescriptor, environment))
    store.add(EngineConnection(EngineConnectionId("1"), "Docker", docker, environment, mapOf("context" to "default")))

    val state = api.state()
    val remote = AccessEnvironmentDto(environment.rootPath.toString(), environment.name)
    assertEquals(listOf(local, remote), state.accessEnvironments)
    assertEquals(listOf(EngineConnectionDto("1", "Docker", "docker", remote, mapOf("context" to "default"))), state.connections)
    assertEquals(listOf(EngineProviderDto("docker", "docker", "docker-cli")), state.providers)
    assertEquals(environment, remote.toDescriptorOrNull())
    assertEquals(LocalEelDescriptor, local.toDescriptorOrNull())
    assertNull(AccessEnvironmentDto("/no-such-environment", "Gone").toDescriptorOrNull())
  }

  @Test
  fun `a save removes, updates and adds in one edit and gives the saved connections`(): Unit = timeoutRunBlocking {
    val store = EngineConnectionStore()
    val api = api(store)
    val first = EngineConnectionDto("1", "Docker", "docker", local, mapOf("context" to "default"))
    val second = EngineConnectionDto("2", "Podman", "podman", local, emptyMap())
    val firstSave = api.save(EngineConnectionChangesDto(emptyList(), emptyList(), listOf(first, second)))
    assertEquals(EngineSaveResultDto.Saved(listOf(first, second)), firstSave)

    val renamed = second.copy(name = "Podman machine")
    val third = EngineConnectionDto("3", "Colima", "docker", local, mapOf("context" to "colima"))
    val result = api.save(EngineConnectionChangesDto(listOf("1", "no-such-id"), listOf(renamed), listOf(third)))

    assertEquals(EngineSaveResultDto.Saved(listOf(renamed, third)), result)
    assertEquals(listOf(renamed, third), api.state().connections)
    assertEquals(listOf(EngineConnectionId("2"), EngineConnectionId("3")), store.connections.value.map { it.id })
  }

  @Test
  fun `a refused save changes nothing and names the connection`(): Unit = timeoutRunBlocking {
    val store = EngineConnectionStore()
    val api = api(store)
    val saved = EngineConnectionDto("1", "Docker", "docker", local, emptyMap())
    api.save(EngineConnectionChangesDto(emptyList(), emptyList(), listOf(saved)))
    val before = store.state

    val missing = EngineConnectionDto("2", "Gone", "docker", local, emptyMap())
    assertEquals(EngineSaveResultDto.Failed(EngineSaveProblemDto.ConnectionMissing("Gone")),
                 api.save(EngineConnectionChangesDto(listOf("1"), listOf(missing), emptyList())))
    assertEquals(EngineSaveResultDto.Failed(EngineSaveProblemDto.DuplicateId("Other")),
                 api.save(EngineConnectionChangesDto(emptyList(), emptyList(), listOf(saved.copy(name = "Other")))))
    assertEquals(before, store.state)
    assertEquals(listOf(saved), api.state().connections)
  }

  @Test
  fun `a connection whose access environment does not resolve is not saved`(): Unit = timeoutRunBlocking {
    val store = EngineConnectionStore()
    val api = api(store)
    val gone = AccessEnvironmentDto("/no-such-environment", "Gone")
    val connection = EngineConnectionDto("1", "Local Docker", "docker", local, emptyMap())
    val unresolved = EngineConnectionDto("2", "Docker", "docker", gone, emptyMap())

    val added = api.save(EngineConnectionChangesDto(emptyList(), emptyList(), listOf(connection, unresolved)))
    assertEquals(EngineSaveResultDto.Failed(EngineSaveProblemDto.EnvironmentUnavailable("Docker", "Gone")), added)
    assertEquals(emptyList<EngineConnection>(), store.connections.value)

    api.save(EngineConnectionChangesDto(emptyList(), emptyList(), listOf(connection)))
    val updated = api.save(EngineConnectionChangesDto(emptyList(), listOf(connection.copy(accessEnvironment = gone)), emptyList()))
    assertEquals(EngineSaveResultDto.Failed(EngineSaveProblemDto.EnvironmentUnavailable("Local Docker", "Gone")), updated)
    assertEquals(listOf(connection), api.state().connections)
  }

  @Test
  fun `a store that throws makes the save throw`(): Unit = timeoutRunBlocking {
    val api = ContainerEngineSettingsApiImpl({ FailingStore }, { emptyList() }, { emptyList() })
    val connection = EngineConnectionDto("1", "Docker", "docker", local, emptyMap())
    val failure = runCatching { api.save(EngineConnectionChangesDto(emptyList(), emptyList(), listOf(connection))) }.exceptionOrNull()
    assertInstanceOf(IllegalStateException::class.java, failure)
  }

  @Test
  fun `the discovery gives the candidates of the provider in the access environment with the default of the tool`(): Unit = timeoutRunBlocking {
    val other = object : EelDescriptor {
      override val name: String = "other"
      override val osFamily: EelOsFamily = EelOsFamily.Posix
    }
    val desktop = EngineCandidate("Docker (desktop-linux)", docker, LocalEelDescriptor, mapOf("context" to "desktop-linux"), isToolDefault = true)
    val foreign = EngineCandidate("Podman (machine)", podman, LocalEelDescriptor, emptyMap())
    val elsewhere = EngineCandidate("Docker (other)", docker, other, emptyMap())
    val provider = FakeProvider(docker, EngineResult.Success(listOf(desktop, foreign, elsewhere)))
    val api = api(EngineConnectionStore(), providers = listOf(provider))

    val expected = EngineCandidateDto("Docker (desktop-linux)", "docker", local, mapOf("context" to "desktop-linux"), isToolDefault = true)
    assertEquals(EngineDiscoveryDto(listOf(expected), null), api.discover(local, "docker"))
    assertEquals(EngineDiscoveryDto(emptyList(), null), api.discover(local, "podman"))
    assertEquals(EngineDiscoveryDto(emptyList(), null), api.discover(AccessEnvironmentDto("/no-such-environment", "Gone"), "docker"))
  }

  @Test
  fun `the discovery gives the reason when it finds nothing`(): Unit = timeoutRunBlocking {
    val api = api(EngineConnectionStore(), providers = listOf(
      FakeProvider(docker, EngineResult.MissingPrerequisite("docker is not found in Local.")),
      FakeProvider(podman, EngineResult.Failure(125, "\n  Error: the host is down  \nmore details\n")),
      FailingProvider(EngineProviderId("failing")),
      FakeProvider(EngineProviderId("empty"), EngineResult.Success(emptyList())),
      FakeProvider(EngineProviderId("unsupported"), EngineResult.Unsupported),
    ))

    assertEquals(EngineDiscoveryDto(emptyList(), EngineProblemDto.Reason("docker is not found in Local.")), api.discover(local, "docker"))
    assertEquals(EngineDiscoveryDto(emptyList(), EngineProblemDto.CliFailed(125, "Error: the host is down")), api.discover(local, "podman"))
    assertEquals(EngineDiscoveryDto(emptyList(), EngineProblemDto.CliFailed(null, "no engine")), api.discover(local, "failing"))
    assertEquals(EngineDiscoveryDto(emptyList(), null), api.discover(local, "empty"))
    assertEquals(EngineDiscoveryDto(emptyList(), null), api.discover(local, "unsupported"))
  }

  @Test
  fun `a failure without error output has no error line`() {
    assertEquals(EngineProblemDto.CliFailed(1, null), engineProblemOf(EngineResult.Failure(1, " \n")))
    assertEquals(EngineProblemDto.CliFailed(null, null), engineProblemOf(EngineResult.Failure(null, "")))
    assertNull(engineProblemOf(EngineResult.MissingContainer))
  }

  private fun api(
    store: EngineConnectionStore,
    providers: List<EngineProvider> = listOf(FakeProvider(docker, EngineResult.Success(emptyList()))),
    environments: List<EelDescriptor> = emptyList(),
  ): ContainerEngineSettingsApiImpl = ContainerEngineSettingsApiImpl({ store }, { providers }, { environments })

  private class FakeProvider(override val id: EngineProviderId, val result: EngineResult<List<EngineCandidate>>) : EngineProvider {
    override val displayName: String get() = id.value

    override val toolName: String get() = "${id.value}-cli"

    override suspend fun discover(accessEnvironment: EelDescriptor): EngineResult<List<EngineCandidate>> = result

    override suspend fun operations(connection: EngineConnection): EngineResult<ContainerOperations> = EngineResult.Unsupported
  }

  private class FailingProvider(override val id: EngineProviderId) : EngineProvider {
    override val displayName: String get() = id.value

    override suspend fun discover(accessEnvironment: EelDescriptor): EngineResult<List<EngineCandidate>> =
      throw IllegalStateException("no engine")

    override suspend fun operations(connection: EngineConnection): EngineResult<ContainerOperations> = EngineResult.Unsupported
  }

  /** A store whose save fails, as a store with a broken persistence does. */
  private object FailingStore : MutableEngineConnectionList {
    override val connections: StateFlow<List<EngineConnection>> = MutableStateFlow(emptyList())

    override fun add(connection: EngineConnection): Boolean = error("The store is broken")

    override fun replace(connection: EngineConnection): Boolean = error("The store is broken")

    override fun remove(id: EngineConnectionId): Boolean = error("The store is broken")

    override fun save(removed: List<EngineConnectionId>, replaced: List<EngineConnection>, added: List<EngineConnection>): EngineConnectionSave =
      error("The store is broken")
  }

  private object NoRootDescriptor : EelDescriptor {
    override val name: String = "No root"
    override val osFamily: EelOsFamily = EelOsFamily.Posix
  }
}
