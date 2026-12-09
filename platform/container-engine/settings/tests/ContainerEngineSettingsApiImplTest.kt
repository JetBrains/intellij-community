// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings

import com.intellij.platform.containerEngine.ContainerExecRequest
import com.intellij.platform.containerEngine.ContainerOperations
import com.intellij.platform.containerEngine.ContainerRef
import com.intellij.platform.containerEngine.ContainerSnapshot
import com.intellij.platform.containerEngine.ContainerState
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineCliCall
import com.intellij.platform.containerEngine.EngineContext
import com.intellij.platform.containerEngine.EngineProvider
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.settings.shared.EngineCallDto
import com.intellij.platform.containerEngine.settings.shared.EngineContextDto
import com.intellij.platform.containerEngine.settings.shared.EngineProblemDto
import com.intellij.platform.containerEngine.settings.shared.EngineSettingsDto
import com.intellij.platform.containerEngine.settings.shared.EngineStatusDto
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelProcess
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

@TestApplication
class ContainerEngineSettingsApiImplTest {
  private val docker = EngineProviderId("docker")
  private val podman = EngineProviderId("podman")

  @Test
  fun `the engines have one entry for each provider with a tool and keep the custom path`(): Unit = timeoutRunBlocking {
    val store = EngineCliPathStore()
    store.replaceCustomExecutables(setOf(podman), mapOf(podman to "/opt/podman"))
    val api = api(store, FakeProvider(docker), FakeProvider(EngineProviderId("no-tool"), toolName = null), FakeProvider(podman))

    assertEquals(
      listOf(EngineSettingsDto("docker", "docker", "docker-cli", null), EngineSettingsDto("podman", "podman", "podman-cli", "/opt/podman")),
      api.engines(),
    )
  }

  @Test
  fun `a save replaces the whole map, drops a blank path and trims a path`(): Unit = timeoutRunBlocking {
    val store = EngineCliPathStore()
    val api = api(store, FakeProvider(docker), FakeProvider(podman))

    api.saveCustomExecutables(mapOf("docker" to " /opt/docker ", "podman" to "/opt/podman"))
    assertEquals(mapOf(docker to "/opt/docker", podman to "/opt/podman"), store.customExecutables.value)

    api.saveCustomExecutables(mapOf("podman" to "  "))
    assertEquals(emptyMap<EngineProviderId, String>(), store.customExecutables.value)
    assertEquals(listOf(null, null), api.engines().map { it.customExecutable })
  }

  @Test
  fun `the engines come in the order of Docker, Podman, and the other providers by display name`(): Unit = timeoutRunBlocking {
    val providers = listOf(EngineProviderId("zeta"), podman, EngineProviderId("alpha"), docker).map { FakeProvider(it) }
    val api = api(EngineCliPathStore(), *providers.toTypedArray())

    assertEquals(listOf("docker", "podman", "alpha", "zeta"), api.engines().map { it.providerId })
  }

  @Test
  fun `a save keeps the stored path of a provider that the engines do not list`(): Unit = timeoutRunBlocking {
    val store = EngineCliPathStore()
    val gone = EngineProviderId("gone")
    store.replaceCustomExecutables(setOf(gone, docker), mapOf(gone to "/opt/gone", docker to "/opt/docker"))
    val api = api(store, FakeProvider(docker), FakeProvider(podman), FakeProvider(EngineProviderId("no-tool"), toolName = null))

    api.saveCustomExecutables(mapOf("podman" to "/opt/podman", "gone" to "/ignored", "no-tool" to "/ignored"))

    assertEquals(mapOf(gone to "/opt/gone", podman to "/opt/podman"), store.customExecutables.value)
  }

  @Test
  fun `a quoted custom path runs without the quotes`(): Unit = timeoutRunBlocking {
    val provider = FakeProvider(docker, contexts = EngineResult.Success(emptyList()))
    api(EngineCliPathStore(), provider).inspect("docker", " \"/opt/docker\" ")
    assertEquals(listOf(mapOf("executable" to "/opt/docker")), provider.parametersSeen)
  }
  @Test
  fun `an inspection lists the contexts and counts the containers of the current context`(): Unit = timeoutRunBlocking {
    val provider = FakeProvider(
      docker,
      contexts = EngineResult.Success(
        listOf(EngineContext("default", "unix:///var/run/docker.sock", false), EngineContext("desktop", "npipe://", true))
      ),
      containers = listOf(snapshot("a", ContainerState.RUNNING), snapshot("b", ContainerState.NOT_RUNNING)),
    )
    val inspection = api(EngineCliPathStore(), provider).inspect("docker", "/opt/docker")

    assertNull(inspection.detectedExecutable)
    assertEquals(
      listOf(EngineContextDto("default", "unix:///var/run/docker.sock", false), EngineContextDto("desktop", "npipe://", true)),
      inspection.contexts,
    )
    assertEquals(EngineStatusDto.Connected(2), inspection.status)
    assertEquals(listOf(mapOf("executable" to "/opt/docker")), provider.parametersSeen)
    assertEquals("desktop", provider.connectionSeen?.parameters?.get("context"))
  }

  @Test
  fun `an inspection of an absent executable gives CliNotFound and an unknown provider too`(): Unit = timeoutRunBlocking {
    val absent = EngineResult.MissingPrerequisite("docker-cli is not found.", isExecutableAbsent = true)
    val api = api(EngineCliPathStore(), FakeProvider(docker, contexts = absent), FakeProvider(podman, contexts = absent))

    assertEquals(EngineStatusDto.CliNotFound, api.inspect("docker", null).status)
    assertEquals(EngineStatusDto.CliNotFound, api.inspect("podman", null).status)
    assertEquals(EngineStatusDto.CliNotFound, api.inspect("unknown", null).status)
  }

  @Test
  fun `an inspection gives the problem of a result that is not a success and keeps the contexts`(): Unit = timeoutRunBlocking {
    val contexts = EngineResult.Success(listOf(EngineContext("default", "unix:///x", true)))
    val api = api(
      EngineCliPathStore(),
      FakeProvider(docker, contexts = EngineResult.Failure(1, "\n Error: no daemon \nmore")),
      FakeProvider(podman, contexts = EngineResult.Success(listOf(EngineContext("default", "unix:///x", false)))),
      FakeProvider(
        EngineProviderId("list"), contexts = contexts, listResult = EngineResult.Unsupported,
      ),
    )
    val failed = api.inspect("docker", null)
    val failedReason = EngineProblemDto.Reason(
      "The docker CLI failed with the exit code 1.", outputLines = listOf("Error: no daemon", "more"),
    )
    assertEquals(EngineStatusDto.CannotConnect(failedReason), failed.status)
    assertEquals(emptyList<EngineContextDto>(), failed.contexts)

    val noDefault = api.inspect("podman", null)
    val reason = EngineProblemDto.Reason("The podman CLI did not report its current context.")
    assertEquals(EngineStatusDto.CannotConnect(reason), noDefault.status)
    assertEquals(listOf(EngineContextDto("default", "unix:///x", false)), noDefault.contexts)

    val cannotCheck = EngineProblemDto.Reason("The IDE cannot check the engine.")
    assertEquals(EngineStatusDto.CannotConnect(cannotCheck), api.inspect("list", null).status)
  }

  @Test
  fun `an inspection of a provider that throws gives a failed engine`(): Unit = timeoutRunBlocking {
    val api = api(EngineCliPathStore(), FakeProvider(docker, failure = IllegalStateException("no engine")))
    val status = api.inspect("docker", null).status
    val reason = EngineProblemDto.Reason("The IDE cannot check the engine.", outputLines = listOf("no engine"))
    assertEquals(EngineStatusDto.CannotConnect(reason), status)
  }

  @Test
  fun `a blank custom path is the same as no custom path`(): Unit = timeoutRunBlocking {
    val provider = FakeProvider(docker, contexts = EngineResult.Success(emptyList()))
    api(EngineCliPathStore(), provider).inspect("docker", "  ")
    assertEquals(listOf(emptyMap<String, String>()), provider.parametersSeen)
  }

  @Test
  fun `a failure gives its title sentence and the lines of its output, and a missing prerequisite gives its reason and its call`() {
    val exited = engineProblemOf(EngineResult.Failure(1, " \n"), "Docker")
    assertEquals(EngineProblemDto.Reason("The Docker CLI failed with the exit code 1."), exited)
    val notStarted = engineProblemOf(EngineResult.Failure(null, ""), "Docker")
    assertEquals(EngineProblemDto.Reason("The IDE cannot start the Docker CLI."), notStarted)
    val unreadable = EngineResult.Failure(0, "x\ny", kind = EngineResult.Failure.Kind.UNREADABLE_OUTPUT)
    val unreadableReason = EngineProblemDto.Reason("The IDE cannot read the answer of the Docker CLI.", outputLines = listOf("x", "y"))
    assertEquals(unreadableReason, engineProblemOf(unreadable, "Docker"))
    assertNull(engineProblemOf(EngineResult.MissingContainer, "Docker"))
    assertNull(engineProblemOf(EngineResult.Unsupported, "Docker"))
    val withLines = engineProblemOf(EngineResult.Failure(2, "\n  Error: no daemon \nmore"), "Docker")
    val withLinesReason = EngineProblemDto.Reason(
      "The Docker CLI failed with the exit code 2.", outputLines = listOf("Error: no daemon", "more"),
    )
    assertEquals(withLinesReason, withLines)
    val call = EngineCliCall(" podman ps ", 125, "Cannot connect to Podman.\nmore")
    val notRunning = engineProblemOf(EngineResult.MissingPrerequisite("The Podman engine does not run.", call = call), "Podman")
    val notRunningReason = EngineProblemDto.Reason(
      "The Podman engine does not run.", EngineCallDto("podman ps", 125), listOf("Cannot connect to Podman.", "more"),
    )
    assertEquals(notRunningReason, notRunning)
    assertEquals(EngineProblemDto.Reason("x"), engineProblemOf(EngineResult.MissingPrerequisite("x"), "Docker"))
  }

  @Test
  fun `the details have a call without an exit code and at most twelve lines from the end, or from the start for an unreadable answer`() {
    val call = EngineCliCall("docker ps", null, "", EngineCliCall.NoExitCode.TIMED_OUT)
    val timedOut = engineProblemOf(EngineResult.Failure(null, "", call, EngineResult.Failure.Kind.LOST), "Docker")
    assertEquals(EngineCallDto("docker ps", null, EngineCallDto.NoExitCode.TIMED_OUT), (timedOut as EngineProblemDto.Reason).call)

    val output = (1..20).joinToString("\n") { "line $it" } + "\n" + "x".repeat(300)
    val tail = engineProblemOf(EngineResult.Failure(1, output), "Docker") as EngineProblemDto.Reason
    assertEquals(12, tail.outputLines.size)
    assertEquals("line 10", tail.outputLines.first())
    assertEquals(200, tail.outputLines.last().length)
    val head = engineProblemOf(EngineResult.Failure(1, output, kind = EngineResult.Failure.Kind.UNREADABLE_OUTPUT), "Docker")
    assertEquals((1..12).map { "line $it" }, (head as EngineProblemDto.Reason).outputLines)
  }

  private fun api(store: EngineCliPathStore, vararg providers: EngineProvider) =
    ContainerEngineSettingsApiImpl({ store }, { providers.toList() })

  private fun snapshot(name: String, state: ContainerState) = ContainerSnapshot(ContainerRef(docker, name), name, state, null)

  /** A provider with fixed answers. [parametersSeen] holds the parameters of each call of [listContexts]. */
  private class FakeProvider(
    override val id: EngineProviderId,
    override val toolName: String? = "${id.value}-cli",
    private val contexts: EngineResult<List<EngineContext>> = EngineResult.Success(emptyList()),
    private val containers: List<ContainerSnapshot> = emptyList(),
    private val listResult: EngineResult<List<ContainerSnapshot>>? = null,
    private val failure: Exception? = null,
  ) : EngineProvider {
    val parametersSeen = ArrayList<Map<String, String>>()
    var connectionSeen: EngineConnection? = null

    override val displayName: String get() = id.value

    override fun connectionParameters(context: String?, executable: String?): Map<String, String> =
      buildMap {
        context?.let { put("context", it) }
        executable?.let { put("executable", it) }
      }

    override suspend fun listContexts(
      accessEnvironment: EelDescriptor,
      parameters: Map<String, String>,
    ): EngineResult<List<EngineContext>> {
      failure?.let { throw it }
      parametersSeen += parameters
      return contexts
    }

    override suspend fun operations(connection: EngineConnection): EngineResult<ContainerOperations> {
      connectionSeen = connection
      return EngineResult.Success(object : ContainerOperations {
        override suspend fun list(): EngineResult<List<ContainerSnapshot>> = listResult ?: EngineResult.Success(containers)

        override suspend fun inspect(container: ContainerRef): EngineResult<ContainerSnapshot> = EngineResult.Unsupported

        override suspend fun exec(container: ContainerRef, request: ContainerExecRequest): EngineResult<EelProcess> =
          EngineResult.Unsupported
      })
    }
  }
}
