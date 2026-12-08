// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.platform.containerEngine.ContainerExecRequest
import com.intellij.platform.containerEngine.ContainerOperations
import com.intellij.platform.containerEngine.ContainerRef
import com.intellij.platform.containerEngine.ContainerSnapshot
import com.intellij.platform.containerEngine.ContainerState
import com.intellij.platform.containerEngine.EngineCandidate
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineConnectionId
import com.intellij.platform.containerEngine.EngineConnectionKey
import com.intellij.platform.containerEngine.EngineProvider
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.docker.DOCKER_PROVIDER_ID
import com.intellij.platform.containerEngine.eel.ContainerEelDescriptor
import com.intellij.platform.containerEngine.eel.impl.ContainerEelUnavailableException.Reason
import com.intellij.platform.containerEngine.podman.PODMAN_PROVIDER_ID
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.EelPathBoundDescriptor
import com.intellij.platform.eel.EelProcess
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

/** The effective connections, the resolution of a key, and the "Containers" tab with detected connections. */
class ContainerEngineConnectionsTest {
  private val scope = CoroutineScope(Job())

  @AfterEach
  fun tearDown() {
    scope.cancel()
  }

  private class PathBound(override val rootPath: Path) : EelPathBoundDescriptor {
    override val name: String = "path bound"
    override val osFamily: EelOsFamily = EelOsFamily.Posix
  }

  /**
   * A provider with the context parameter [contextKey]. [answer] gives the tool default, and [calls] records the environment and
   * the parameters of each call.
   */
  private class ScriptedProvider(
    override val id: EngineProviderId,
    private val contextKey: String,
    private val label: String,
    @Volatile var answer: suspend (EelDescriptor, Map<String, String>) -> EngineResult<String?>,
    @Volatile var operationsResult: suspend (EngineConnection) -> EngineResult<ContainerOperations> =
      { throw AssertionError("No operations") },
  ) : EngineProvider {
    val calls = CopyOnWriteArrayList<Pair<EelDescriptor, Map<String, String>>>()

    val connectionsWithOperations = CopyOnWriteArrayList<EngineConnection>()

    override val displayName: String get() = label

    override fun contextOf(parameters: Map<String, String>): String? = parameters[contextKey]?.takeIf { it.isNotBlank() }

    override fun parametersOfContext(context: String?): Map<String, String> =
      if (context.isNullOrBlank()) emptyMap() else mapOf(contextKey to context)

    override fun displayNameOfContext(context: String?): String = if (context == null) label else "$label ($context)"

    override suspend fun toolDefaultContext(accessEnvironment: EelDescriptor, parameters: Map<String, String>): EngineResult<String?> {
      calls += accessEnvironment to parameters
      return answer(accessEnvironment, parameters)
    }

    override suspend fun discover(accessEnvironment: EelDescriptor): EngineResult<List<EngineCandidate>> =
      throw AssertionError("Unexpected discovery")

    override suspend fun operations(connection: EngineConnection): EngineResult<ContainerOperations> {
      connectionsWithOperations += connection
      return operationsResult(connection)
    }
  }

  private fun docker(
    current: String? = null,
    operations: suspend (EngineConnection) -> EngineResult<ContainerOperations> = { throw AssertionError("Unexpected operations") },
  ) = ScriptedProvider(DOCKER_PROVIDER_ID, "context", "Docker", { _, _ -> EngineResult.Success(current) }, operations)

  private fun podman(
    current: String? = null,
    operations: suspend (EngineConnection) -> EngineResult<ContainerOperations> = { throw AssertionError("Unexpected operations") },
  ) = ScriptedProvider(PODMAN_PROVIDER_ID, "connection", "Podman", { _, _ -> EngineResult.Success(current) }, operations)

  private fun saved(
    providerId: EngineProviderId,
    id: String,
    name: String,
    parameters: Map<String, String> = emptyMap(),
    environment: EelDescriptor = LocalEelDescriptor,
  ) = EngineConnection(EngineConnectionId(id), name, providerId, environment, parameters)

  private fun environment(
    providers: List<EngineProvider>,
    saved: List<EngineConnection> = emptyList(),
    cache: ToolDefaultCache = ToolDefaultCache(scope),
  ) = DiscoveringContainerDeployEnvironment({ providers }, { saved }, { cache })

  private suspend fun ScriptedProvider.awaitCallCount(count: Int) {
    withTimeout(5.seconds) { while (calls.size < count) delay(5) }
  }

  private suspend fun ContainerDeployEnvironment.effective(): List<EffectiveConnection> =
    listEffective(5.seconds) { }.entries.map { it.first }

  private fun List<EffectiveConnection>.summary(): List<String> =
    map { "${it.connection.providerId}:${it.key}:${it.connection.name}" }

  private fun key(value: String) = EngineConnectionKey(value)

  private val absent = EngineResult.MissingPrerequisite("no tool", isExecutableAbsent = true)

  // region The effective connections

  @Test
  fun `without a saved connection the connections are the tool defaults of Docker and Podman`(): Unit = timeoutRunBlocking {
    val docker = docker("desktop-linux")
    val podman = podman("podman-machine-default-root")

    val connections = environment(listOf(docker, podman)).effective()

    assertEquals(
      listOf(
        "docker:local-desktop-linux:Docker (desktop-linux)",
        "podman:local-podman-machine-default-root:Podman (podman-machine-default-root)",
      ),
      connections.summary(),
    )
    assertEquals(mapOf("context" to "desktop-linux"), connections[0].connection.parameters)
    assertEquals(mapOf("connection" to "podman-machine-default-root"), connections[1].connection.parameters)
    assertTrue(connections.all { it.connection.accessEnvironment == LocalEelDescriptor && it.failure == null })
    // The number of CLI calls: one call of the tool default for each provider.
    assertEquals(listOf<Pair<EelDescriptor, Map<String, String>>>(LocalEelDescriptor to emptyMap()), docker.calls)
    assertEquals(1, podman.calls.size)
  }

  @Test
  fun `the native engine of Podman gives the key without a context`(): Unit = timeoutRunBlocking {
    val connections = environment(listOf(podman(current = null))).effective()

    assertEquals(listOf("podman:local:Podman"), connections.summary())
    assertEquals(emptyMap<String, String>(), connections.single().connection.parameters)
  }

  @Test
  fun `an absent tool gives no connection and no detection failure`(): Unit = timeoutRunBlocking {
    val docker = docker()
    docker.answer = { _, _ -> absent }

    val listing = environment(listOf(docker)).listEffective(5.seconds) { }

    assertEquals(emptyList<EffectiveConnection>(), listing.entries.map { it.first })
    assertFalse(listing.isDetectionFailed)
  }

  @Test
  fun `a tool that gave no answer gives no connection and a detection failure`(): Unit = timeoutRunBlocking {
    val answers = listOf<suspend (EelDescriptor, Map<String, String>) -> EngineResult<String?>>(
      { _, _ -> EngineResult.MissingPrerequisite("The tool did not answer in 20 seconds.") },
      { _, _ -> EngineResult.Failure(1, "boom") },
      { _, _ -> EngineResult.Unsupported },
      { _, _ -> throw IllegalStateException("A broken provider") },
      { _, _ -> awaitCancellation() },
    )
    for (answer in answers) {
      val docker = docker()
      docker.answer = answer

      val listing = environment(listOf(docker)).listEffective(100.milliseconds) { }

      assertEquals(emptyList<EffectiveConnection>(), listing.entries.map { it.first })
      assertTrue(listing.isDetectionFailed)
    }
  }

  @Test
  fun `the tool defaults of one listing run at the same time`(): Unit = timeoutRunBlocking {
    val dockerStarted = CompletableDeferred<Unit>()
    val podmanStarted = CompletableDeferred<Unit>()
    val docker = docker()
    val podman = podman()
    // Each call waits for the start of the other one. A sequential run never ends.
    docker.answer = { _, _ -> dockerStarted.complete(Unit); podmanStarted.await(); EngineResult.Success("a") }
    podman.answer = { _, _ -> podmanStarted.complete(Unit); dockerStarted.await(); EngineResult.Success("b") }

    val connections = environment(listOf(docker, podman)).effective()

    assertEquals(listOf("docker:local-a:Docker (a)", "podman:local-b:Podman (b)"), connections.summary())
  }

  @Test
  fun `a saved connection with the key of the detected connection replaces it and keeps its position`(): Unit = timeoutRunBlocking {
    val docker = docker("desktop-linux")
    val podman = podman("p")
    val saved = listOf(
      saved(PODMAN_PROVIDER_ID, "uuid-2", "My Podman", mapOf("connection" to "p")),
      saved(DOCKER_PROVIDER_ID, "uuid-1", "My Docker", mapOf("context" to "desktop-linux", "executable" to "/opt/docker")),
    )

    val connections = environment(listOf(docker, podman), saved).effective()

    assertEquals(listOf("docker:local-desktop-linux:My Docker", "podman:local-p:My Podman"), connections.summary())
    assertEquals(mapOf("context" to "desktop-linux", "executable" to "/opt/docker"), connections[0].connection.parameters)
    // A saved connection with a context runs no call of the tool default.
    assertEquals(1, docker.calls.size)
  }

  @Test
  fun `a saved connection with a new key follows the detected connections`(): Unit = timeoutRunBlocking {
    val saved = listOf(saved(DOCKER_PROVIDER_ID, "uuid-1", "Colima", mapOf("context" to "colima")))

    val connections = environment(listOf(docker("desktop-linux")), saved).effective()

    assertEquals(listOf("docker:local-desktop-linux:Docker (desktop-linux)", "docker:local-colima:Colima"), connections.summary())
  }

  @Test
  fun `two saved connections with the same key are one connection and the first one wins`(): Unit = timeoutRunBlocking {
    val saved = listOf(
      saved(DOCKER_PROVIDER_ID, "uuid-1", "First", mapOf("context" to "colima")),
      saved(DOCKER_PROVIDER_ID, "uuid-2", "Second", mapOf("context" to "colima", "executable" to "/x")),
    )

    val connections = environment(listOf(docker("desktop-linux")), saved).effective()

    assertEquals(listOf("docker:local-desktop-linux:Docker (desktop-linux)", "docker:local-colima:First"), connections.summary())
  }

  @Test
  fun `a saved connection with a context wins over a saved connection without a context placed first`(): Unit = timeoutRunBlocking {
    val saved = listOf(
      saved(DOCKER_PROVIDER_ID, "uuid-1", "Without a context", mapOf("executable" to "/first")),
      saved(DOCKER_PROVIDER_ID, "uuid-2", "With a context", mapOf("context" to "desktop-linux", "executable" to "/second")),
    )

    val connections = environment(listOf(docker("desktop-linux")), saved).effective()

    assertEquals(listOf("docker:local-desktop-linux:With a context"), connections.summary())
    assertEquals(mapOf("context" to "desktop-linux", "executable" to "/second"), connections.single().connection.parameters)
  }

  @Test
  fun `the same key of two providers gives two connections`(): Unit = timeoutRunBlocking {
    val connections = environment(listOf(docker("x"), podman("x"))).effective()

    assertEquals(listOf("docker:local-x:Docker (x)", "podman:local-x:Podman (x)"), connections.summary())
  }

  @Test
  fun `a saved connection without a context follows the tool default of its own executable`(): Unit = timeoutRunBlocking {
    val docker = docker()
    docker.answer = { _, parameters -> EngineResult.Success(if (parameters["executable"] == "/opt/docker") "colima" else "desktop-linux") }
    val saved = listOf(saved(DOCKER_PROVIDER_ID, "uuid-1", "My Docker", mapOf("executable" to "/opt/docker")))

    val connections = environment(listOf(docker), saved).effective()

    assertEquals(listOf("docker:local-desktop-linux:Docker (desktop-linux)", "docker:local-colima:My Docker"), connections.summary())
    // The connection gets the context in its parameters.
    assertEquals(mapOf("executable" to "/opt/docker", "context" to "colima"), connections[1].connection.parameters)
    assertFalse(connections[1].hasContext)
    // The number of CLI calls: one for the detection and one for the connection with its own executable.
    assertEquals(listOf(emptyMap(), mapOf("executable" to "/opt/docker")), docker.calls.map { it.second }.sortedBy { it.size })
  }

  @Test
  fun `a saved connection without a context shares the tool default of the detection`(): Unit = timeoutRunBlocking {
    val docker = docker("desktop-linux")
    val saved = listOf(saved(DOCKER_PROVIDER_ID, "uuid-1", "My Docker"))

    val connections = environment(listOf(docker), saved).effective()

    assertEquals(listOf("docker:local-desktop-linux:My Docker"), connections.summary())
    assertEquals(1, docker.calls.size)
  }

  @Test
  fun `a saved connection without a tool default gets the key without a context and the failure`(): Unit = timeoutRunBlocking {
    val docker = docker()
    docker.answer = { _, _ -> EngineResult.Failure(1, "boom") }
    val saved = listOf(saved(DOCKER_PROVIDER_ID, "uuid-1", "My Docker", mapOf("executable" to "/opt/docker")))

    val connections = environment(listOf(docker), saved).effective()

    assertEquals(listOf("docker:local:My Docker"), connections.summary())
    assertEquals(mapOf("executable" to "/opt/docker"), connections.single().connection.parameters)
    assertEquals("Engine failed", connections.single().failure?.summary)
  }

  @Test
  fun `a saved connection of another environment gets the key of that environment and its own tool default`(): Unit = timeoutRunBlocking {
    val wsl = PathBound(Path.of("abc"))
    val docker = docker()
    docker.answer = { environment, _ -> EngineResult.Success(if (environment == wsl) "wsl-default" else "desktop-linux") }
    val saved = listOf(
      saved(DOCKER_PROVIDER_ID, "uuid-1", "Docker in WSL", environment = wsl),
      saved(DOCKER_PROVIDER_ID, "uuid-2", "Docker in WSL, named", mapOf("context" to "named"), wsl),
    )

    val connections = environment(listOf(docker), saved).effective()

    assertEquals(
      listOf(
        "docker:local-desktop-linux:Docker (desktop-linux)",
        "docker:env-ba7816bf8f01-wsl-default:Docker in WSL",
        "docker:env-ba7816bf8f01-named:Docker in WSL, named",
      ),
      connections.summary(),
    )
    assertEquals(listOf(LocalEelDescriptor, wsl), docker.calls.map { it.first }.sortedBy { it != LocalEelDescriptor })
  }

  @Test
  fun `a saved connection of an unsupported environment is skipped`(): Unit = timeoutRunBlocking {
    val saved = listOf(
      saved(DOCKER_PROVIDER_ID, "uuid-1", "Remote", environment = FakeAccessEnvironment),
      saved(EngineProviderId("unknown"), "uuid-3", "Unknown engine"),
    )
    val docker = docker()
    docker.answer = { _, _ -> absent }

    val connections = environment(listOf(docker), saved).effective()

    assertEquals(listOf("unknown:local:Unknown engine"), connections.summary())
    assertEquals(1, docker.calls.size)
  }

  @Test
  fun `a listing starts as soon as the tool default of its own engine is known`(): Unit = timeoutRunBlocking {
    val podmanListed = CompletableDeferred<Unit>()
    val docker = docker()
    val podman = podman("p")
    // The tool default of Docker waits for the end of the listing of Podman. A listing that waits for all tool defaults never ends.
    docker.answer = { _, _ -> podmanListed.await(); EngineResult.Success("d") }
    val environment = environment(listOf(docker, podman))

    val listing = environment.listEffective(5.seconds) { entry ->
      if (entry.connection.providerId == PODMAN_PROVIDER_ID) podmanListed.complete(Unit)
    }

    assertEquals(listOf("docker:local-d:Docker (d)", "podman:local-p:Podman (p)"), listing.entries.map { it.first }.summary())
  }

  @Test
  fun `a tool default is reused for 10 seconds and then refreshed in the background`(): Unit = timeoutRunBlocking {
    val time = TestTimeSource()
    val cache = ToolDefaultCache(scope, time)
    val docker = docker("desktop-linux")
    val environment = environment(listOf(docker), cache = cache)

    environment.effective()
    time += 9.seconds
    environment.effective()
    assertEquals(1, docker.calls.size)

    time += 2.seconds
    environment.effective()
    cache.awaitCalls()
    assertEquals(2, docker.calls.size)
  }

  @Test
  fun `an expired tool default is used at once while a hanging call refreshes it`(): Unit = timeoutRunBlocking {
    val time = TestTimeSource()
    val cache = ToolDefaultCache(scope, time)
    val docker = docker("desktop-linux")
    val environment = environment(listOf(docker), cache = cache)
    environment.effective()
    val gate = CompletableDeferred<EngineResult<String?>>()
    docker.answer = { _, _ -> gate.await() }
    time += 11.seconds

    val during = environment.effective()
    docker.awaitCallCount(2)
    // A listing during the refresh makes no other call.
    environment.effective()

    assertEquals(listOf("docker:local-desktop-linux:Docker (desktop-linux)"), during.summary())
    assertEquals(2, docker.calls.size)
    gate.complete(EngineResult.Success("other"))
    cache.awaitCalls()
    assertEquals(listOf("docker:local-other:Docker (other)"), environment.effective().summary())
  }

  @Test
  fun `two concurrent listings make one call of the tool`(): Unit = timeoutRunBlocking {
    val docker = docker()
    val gate = CompletableDeferred<Unit>()
    docker.answer = { _, _ -> gate.await(); EngineResult.Success("desktop-linux") }
    val environment = environment(listOf(docker))

    val first = async { environment.effective() }
    val second = async { environment.effective() }
    docker.awaitCallCount(1)
    delay(50)
    gate.complete(Unit)

    assertEquals(listOf("docker:local-desktop-linux:Docker (desktop-linux)"), first.await().summary())
    assertEquals(listOf("docker:local-desktop-linux:Docker (desktop-linux)"), second.await().summary())
    assertEquals(1, docker.calls.size)
  }

  @Test
  fun `a failed call after a success keeps the key, the order and the connections`(): Unit = timeoutRunBlocking {
    val time = TestTimeSource()
    val cache = ToolDefaultCache(scope, time)
    val docker = docker("desktop-linux")
    val podman = podman("p")
    val saved = listOf(saved(DOCKER_PROVIDER_ID, "uuid-1", "My Docker", mapOf("executable" to "/opt/docker")))
    val environment = environment(listOf(docker, podman), saved, cache)
    val before = environment.listEffective(5.seconds) { }

    docker.answer = { _, _ -> EngineResult.Failure(1, "boom") }
    podman.answer = { _, _ -> awaitCancellation() }
    time += 11.seconds
    val after = environment.listEffective(100.milliseconds) { }
    cache.awaitCalls()
    val again = environment.listEffective(100.milliseconds) { }

    val expected = listOf("docker:local-desktop-linux:My Docker", "podman:local-p:Podman (p)")
    assertEquals(before.entries.map { it.first }.summary(), after.entries.map { it.first }.summary())
    assertEquals(expected, after.entries.map { it.first }.summary())
    assertEquals(expected, again.entries.map { it.first }.summary())
    assertTrue(again.entries.all { it.first.failure == null })
    assertFalse(again.isDetectionFailed)
    // The first listing and the refresh call the tool for the detection and for the saved connection.
    assertTrue(docker.calls.size >= 4)
  }

  @Test
  fun `an absent tool ends the last known tool default`(): Unit = timeoutRunBlocking {
    val time = TestTimeSource()
    val cache = ToolDefaultCache(scope, time)
    val docker = docker("desktop-linux")
    val environment = environment(listOf(docker), cache = cache)
    assertEquals(1, environment.effective().size)

    docker.answer = { _, _ -> absent }
    time += 11.seconds
    assertEquals(1, environment.effective().size)
    cache.awaitCalls()
    val listing = environment.listEffective(5.seconds) { }

    assertEquals(emptyList<EffectiveConnection>(), listing.entries.map { it.first })
    assertFalse(listing.isDetectionFailed)
  }

  @Test
  fun `an absent tool after a success gives the text that no engine is found`(): Unit = timeoutRunBlocking {
    val time = TestTimeSource()
    val cache = ToolDefaultCache(scope, time)
    val docker = docker("desktop-linux") { EngineResult.Success(ListingOperations(listOf(web))) }
    val tab = tab(environment(listOf(docker), cache = cache))
    assertEquals(1, tab.getRoots().size)

    docker.answer = { _, _ -> absent }
    time += 11.seconds
    tab.getRoots()
    cache.awaitCalls()

    assertEquals(emptyList<Any>(), tab.getRoots())
    assertEquals(ContainerEngineEelBundle.message("file.chooser.no.connections"), tab.getNoEntriesText())
  }

  @Test
  fun `the providers keep their order`(): Unit = timeoutRunBlocking {
    val ids = listOf("zulu", "alpha", "mike", "bravo", "yankee")
    val providers = ids.map { name -> ScriptedProvider(EngineProviderId(name), "c", name, { _, _ -> EngineResult.Success("x") }) }

    val connections = environment(providers).effective()

    assertEquals(ids, connections.map { it.connection.providerId.value })
  }

  @Test
  fun `a saved connection with a failure does not hide a detected connection`(): Unit = timeoutRunBlocking {
    val podman = podman(current = null)
    podman.answer = { _, parameters ->
      if (parameters["executable"] == "/broken") EngineResult.Failure(1, "broken") else EngineResult.Success(null)
    }
    val saved = listOf(saved(PODMAN_PROVIDER_ID, "uuid-1", "Broken Podman", mapOf("executable" to "/broken")))

    val connections = environment(listOf(podman), saved).effective()

    assertEquals(listOf("podman:local:Podman"), connections.summary())
    assertNull(connections.single().failure)
  }

  @Test
  fun `a saved connection with a failure stays when no detected connection has its key`(): Unit = timeoutRunBlocking {
    val podman = podman(current = null)
    podman.answer = { _, _ -> EngineResult.Failure(1, "broken") }
    val saved = listOf(saved(PODMAN_PROVIDER_ID, "uuid-1", "Broken Podman", mapOf("executable" to "/broken")))

    val connections = environment(listOf(podman), saved).effective()

    assertEquals(listOf("podman:local:Broken Podman"), connections.summary())
    assertNotNull(connections.single().failure)
  }

  /** The tool default of the executable `/opt/docker` is colima. The tool default of each other executable is desktop-linux. */
  private fun dockerByExecutable(wsl: EelDescriptor? = null): ScriptedProvider {
    val docker = docker()
    docker.answer = { environment, parameters ->
      EngineResult.Success(
        when {
          environment == wsl -> "wsl-default"
          parameters["executable"] == "/opt/docker" -> "colima"
          else -> "desktop-linux"
        }
      )
    }
    return docker
  }

  @Test
  fun `each effective connection resolves to an equal connection`(): Unit = timeoutRunBlocking {
    val wsl = PathBound(Path.of("abc"))
    val docker = dockerByExecutable(wsl)
    val podman = podman(current = null)
    val saved = listOf(
      saved(DOCKER_PROVIDER_ID, "uuid-1", "My Docker", mapOf("executable" to "/opt/docker")),
      saved(DOCKER_PROVIDER_ID, "uuid-2", "Plain"),
      saved(DOCKER_PROVIDER_ID, "uuid-3", "Explicit", mapOf("context" to "named-x", "executable" to "/e")),
      saved(DOCKER_PROVIDER_ID, "uuid-4", "WSL", mapOf("executable" to "/wsl"), wsl),
      saved(DOCKER_PROVIDER_ID, "uuid-5", "WSL named", mapOf("context" to "named"), wsl),
      saved(PODMAN_PROVIDER_ID, "uuid-6", "Native Podman", mapOf("executable" to "/podman")),
      saved(PODMAN_PROVIDER_ID, "uuid-7", "Podman p", mapOf("connection" to "p")),
    )
    val environment = environment(listOf(docker, podman), saved)

    val connections = environment.effective()

    assertEquals(
      listOf(
        "docker:local-desktop-linux:Plain",
        "podman:local:Native Podman",
        "docker:local-colima:My Docker",
        "docker:local-named-x:Explicit",
        "docker:env-ba7816bf8f01-wsl-default:WSL",
        "docker:env-ba7816bf8f01-named:WSL named",
        "podman:local-p:Podman p",
      ),
      connections.summary(),
    )
    for (effective in connections) {
      val resolved = environment.resolveConnection(effective.connection.providerId, effective.key)
      assertNotNull(resolved, effective.connection.toString())
      assertEquals(effective.connection.parameters, resolved!!.parameters, effective.key.value)
      assertEquals(effective.connection.accessEnvironment, resolved.accessEnvironment, effective.key.value)
      assertEquals(effective.connection.name, resolved.name, effective.key.value)
    }
  }

  @Test
  fun `a failure without an earlier success is not kept`(): Unit = timeoutRunBlocking {
    val docker = docker()
    docker.answer = { _, _ -> EngineResult.Failure(1, "boom") }
    val environment = environment(listOf(docker))

    environment.effective()
    environment.effective()

    assertEquals(2, docker.calls.size)
    docker.answer = { _, _ -> EngineResult.Success("desktop-linux") }
    assertEquals(listOf("docker:local-desktop-linux:Docker (desktop-linux)"), environment.effective().summary())
  }

  // endregion
  // region The resolution of a key

  @Test
  fun `a local key resolves without a saved connection and without a call of the tool`(): Unit = timeoutRunBlocking {
    val docker = docker("desktop-linux")
    val podman = podman()
    val environment = environment(listOf(docker, podman))

    val named = environment.resolveConnection(DOCKER_PROVIDER_ID, key("local-desktop-linux"))!!
    val nameless = environment.resolveConnection(PODMAN_PROVIDER_ID, key("local"))!!

    assertEquals(
      EngineConnection(
        EngineConnectionId("local-desktop-linux"), "Docker (desktop-linux)", DOCKER_PROVIDER_ID, LocalEelDescriptor,
        mapOf("context" to "desktop-linux"),
      ),
      named,
    )
    assertEquals(EngineConnection(EngineConnectionId("local"), "Podman", PODMAN_PROVIDER_ID, LocalEelDescriptor, emptyMap()), nameless)
    assertEquals(0, docker.calls.size + podman.calls.size)
  }

  @Test
  fun `a saved connection with the context of the key wins`(): Unit = timeoutRunBlocking {
    val saved = listOf(
      saved(DOCKER_PROVIDER_ID, "uuid-0", "Without a context", mapOf("executable" to "/first")),
      saved(DOCKER_PROVIDER_ID, "uuid-1", "My Docker", mapOf("context" to "colima", "executable" to "/opt/docker")),
    )
    val docker = docker()

    val resolved = environment(listOf(docker), saved).resolveConnection(DOCKER_PROVIDER_ID, key("local-colima"))!!

    assertEquals(
      EngineConnection(
        EngineConnectionId("uuid-1"), "My Docker", DOCKER_PROVIDER_ID, LocalEelDescriptor,
        mapOf("context" to "colima", "executable" to "/opt/docker"),
      ),
      resolved,
    )
    assertEquals(0, docker.calls.size)
  }

  @Test
  fun `a local key resolves with the first saved connection without a context and no call of the tool`(): Unit = timeoutRunBlocking {
    val docker = docker()
    val saved = listOf(
      saved(DOCKER_PROVIDER_ID, "uuid-0", "Remote", mapOf("executable" to "/remote"), PathBound(Path.of("abc"))),
      saved(DOCKER_PROVIDER_ID, "uuid-1", "My Docker", mapOf("executable" to "/opt/docker")),
      saved(DOCKER_PROVIDER_ID, "uuid-2", "Second", mapOf("executable" to "/second")),
    )
    val environment = environment(listOf(docker), saved)

    val named = environment.resolveConnection(DOCKER_PROVIDER_ID, key("local-desktop-linux"))!!
    val nameless = environment.resolveConnection(DOCKER_PROVIDER_ID, key("local"))!!

    assertEquals(
      EngineConnection(
        EngineConnectionId("uuid-1"), "My Docker", DOCKER_PROVIDER_ID, LocalEelDescriptor,
        mapOf("executable" to "/opt/docker", "context" to "desktop-linux"),
      ),
      named,
    )
    assertEquals(
      EngineConnection(
        EngineConnectionId("uuid-1"), "My Docker", DOCKER_PROVIDER_ID, LocalEelDescriptor, mapOf("executable" to "/opt/docker"),
      ),
      nameless,
    )
    assertEquals(0, docker.calls.size)
  }

  @Test
  fun `a key of another environment resolves with the context of the key and no call of the tool`(): Unit = timeoutRunBlocking {
    val wsl = PathBound(Path.of("abc"))
    val docker = docker()
    val saved = listOf(
      saved(DOCKER_PROVIDER_ID, "uuid-0", "Other environment", environment = PathBound(Path.of("abd"))),
      saved(DOCKER_PROVIDER_ID, "uuid-1", "WSL", mapOf("executable" to "/usr/bin/docker"), wsl),
    )
    val environment = environment(listOf(docker), saved)

    val named = environment.resolveConnection(DOCKER_PROVIDER_ID, key("env-ba7816bf8f01-wsl-default"))!!
    val nameless = environment.resolveConnection(DOCKER_PROVIDER_ID, key("env-ba7816bf8f01"))!!

    assertEquals(
      EngineConnection(
        EngineConnectionId("uuid-1"), "WSL", DOCKER_PROVIDER_ID, wsl,
        mapOf("executable" to "/usr/bin/docker", "context" to "wsl-default"),
      ),
      named,
    )
    assertEquals(mapOf("executable" to "/usr/bin/docker"), nameless.parameters)
    assertEquals(0, docker.calls.size)
    assertNull(environment.resolveConnection(DOCKER_PROVIDER_ID, key("env-ffffffffffff-x")))
    assertNull(environment.resolveConnection(PODMAN_PROVIDER_ID, key("env-ba7816bf8f01-x")))
  }

  @Test
  fun `a key of another environment resolves to a saved connection with a context`(): Unit = timeoutRunBlocking {
    val wsl = PathBound(Path.of("abc"))
    val saved = listOf(saved(DOCKER_PROVIDER_ID, "uuid-1", "WSL", mapOf("context" to "named"), wsl))

    val resolved = environment(listOf(docker()), saved).resolveConnection(DOCKER_PROVIDER_ID, key("env-ba7816bf8f01-named"))

    assertEquals("WSL", resolved?.name)
    assertEquals(wsl, resolved?.accessEnvironment)
  }

  @Test
  fun `the old form with the ID of a saved connection does not resolve and its failure shows no ID`(): Unit = timeoutRunBlocking {
    val uuid = "3f2a9c1e-0b7d-4e8a-9c6f-1d2e3f4a5b6c"
    val saved = listOf(saved(DOCKER_PROVIDER_ID, uuid, "My Docker", mapOf("context" to "colima")))
    val docker = docker()
    val environment = environment(listOf(docker), saved)

    assertNull(environment.resolveConnection(DOCKER_PROVIDER_ID, key(uuid)))
    assertEquals(0, docker.calls.size)

    val descriptor = ContainerEelRoots.descriptorOf(DOCKER_PROVIDER_ID, FULL_ID, key(uuid))!!
    val error = assertThrows<ContainerEelUnavailableException> { resolveContainer(descriptor, environment) }
    assertEquals(Reason.OUTDATED_PATH, error.reason)
    assertEquals(
      "This path is from an earlier version of the IDE. It is not valid now. " +
      "Open the folder again from the Containers tab of Connect to Remote.",
      error.localizedMessage,
    )
    assertEquals("Path from an earlier version", error.failure.summary)
    assertFalse(error.localizedMessage.contains(uuid))
    assertEquals(0, docker.calls.size)
  }

  @Test
  fun `a container root without its provider gives the failure of the provider`(): Unit = timeoutRunBlocking {
    val descriptor = ContainerEelRoots.descriptorOf(DOCKER_PROVIDER_ID, FULL_ID, key("local-desktop-linux"))!!

    val error = assertThrows<ContainerEelUnavailableException> { resolveContainer(descriptor, environment(emptyList())) }

    assertEquals(Reason.PROVIDER_NOT_FOUND, error.reason)
    assertEquals("The IDE does not have the container engine docker.", error.localizedMessage)
  }

  @Test
  fun `a local key resolves a container with the context of the key and no saved connection`(): Unit = timeoutRunBlocking {
    val operations = RecordingOperations(EngineResult.Success(snapshot(DOCKER_PROVIDER_ID, ContainerState.RUNNING)))
    val docker = docker("other") { EngineResult.Success(operations) }
    val descriptor = ContainerEelRoots.descriptorOf(DOCKER_PROVIDER_ID, FULL_ID, key("local-desktop-linux"))!!

    val target = resolveDeployTarget(descriptor, environment(listOf(docker)))

    assertEquals(mapOf("context" to "desktop-linux"), docker.connectionsWithOperations.single().parameters)
    assertEquals(EngineConnectionId("local-desktop-linux"), target.connection.id)
    assertEquals(0, docker.calls.size)
  }

  @Test
  fun `a connection without a context is rejected when its tool default gives another key`(): Unit = timeoutRunBlocking {
    val saved = listOf(saved(DOCKER_PROVIDER_ID, "uuid-1", "My Docker", mapOf("executable" to "/opt/docker")))
    val environment = environment(listOf(dockerByExecutable()), saved)
    environment.effective()

    val detected = environment.resolveConnection(DOCKER_PROVIDER_ID, key("local-desktop-linux"))!!
    val own = environment.resolveConnection(DOCKER_PROVIDER_ID, key("local-colima"))!!

    assertEquals("Docker (desktop-linux)", detected.name)
    assertEquals(mapOf("context" to "desktop-linux"), detected.parameters)
    assertEquals("My Docker", own.name)
    assertEquals(mapOf("executable" to "/opt/docker", "context" to "colima"), own.parameters)
  }

  @Test
  fun `a connection without a context is rejected when its tool default is unavailable`(): Unit = timeoutRunBlocking {
    val wsl = PathBound(Path.of("abc"))
    for (answer in listOf<EngineResult<String?>>(EngineResult.Failure(1, "boom"), absent)) {
      val docker = docker()
      docker.answer = { environment, parameters ->
        if (parameters["executable"] != null || environment == wsl) answer else EngineResult.Success("desktop-linux")
      }
      val saved = listOf(
        saved(DOCKER_PROVIDER_ID, "uuid-1", "My Docker", mapOf("executable" to "/opt/docker")),
        saved(DOCKER_PROVIDER_ID, "uuid-2", "WSL", mapOf("executable" to "/wsl"), wsl),
      )
      val environment = environment(listOf(docker), saved)
      environment.effective()

      val local = environment.resolveConnection(DOCKER_PROVIDER_ID, key("local-x"))!!

      assertEquals("Docker (x)", local.name)
      assertEquals(mapOf("context" to "x"), local.parameters)
      assertNull(environment.resolveConnection(DOCKER_PROVIDER_ID, key("env-ba7816bf8f01-x")))
    }
  }

  @Test
  fun `a connection without a context is accepted when nothing is known about its tool default`(): Unit = timeoutRunBlocking {
    val wsl = PathBound(Path.of("abc"))
    val docker = docker()
    val saved = listOf(
      saved(DOCKER_PROVIDER_ID, "uuid-1", "My Docker", mapOf("executable" to "/opt/docker")),
      saved(DOCKER_PROVIDER_ID, "uuid-2", "WSL", mapOf("executable" to "/wsl"), wsl),
    )
    val environment = environment(listOf(docker), saved)

    val local = environment.resolveConnection(DOCKER_PROVIDER_ID, key("local-x"))!!
    val remote = environment.resolveConnection(DOCKER_PROVIDER_ID, key("env-ba7816bf8f01-x"))!!

    assertEquals("My Docker", local.name)
    assertEquals(mapOf("executable" to "/opt/docker", "context" to "x"), local.parameters)
    assertEquals("WSL", remote.name)
    assertEquals(0, docker.calls.size)
  }

  @Test
  fun `a cached tool default that gives the key wins over a connection with no cached tool default`(): Unit = timeoutRunBlocking {
    val docker = dockerByExecutable()
    val saved = mutableListOf(saved(DOCKER_PROVIDER_ID, "uuid-1", "Cached", mapOf("executable" to "/opt/docker")))
    val environment = environment(listOf(docker), saved)
    environment.effective()
    // The new connection comes first in the saved order, and the cache knows nothing about it.
    saved.add(0, saved(DOCKER_PROVIDER_ID, "uuid-0", "Not cached", mapOf("executable" to "/other")))

    assertEquals("Cached", environment.resolveConnection(DOCKER_PROVIDER_ID, key("local-colima"))?.name)
    assertEquals("Not cached", environment.resolveConnection(DOCKER_PROVIDER_ID, key("local-another"))?.name)
  }

  // endregion
  // region The tab

  private class ListingOperations(private val listed: List<ContainerSnapshot>, private val onList: () -> Unit = {}) : ContainerOperations {
    override suspend fun list(): EngineResult<List<ContainerSnapshot>> {
      onList()
      return EngineResult.Success(listed)
    }

    override suspend fun inspect(container: ContainerRef): EngineResult<ContainerSnapshot> =
      listed.firstOrNull { it.ref.nativeKey.startsWith(container.nativeKey) }?.let { EngineResult.Success(it) }
      ?: EngineResult.MissingContainer

    override suspend fun exec(container: ContainerRef, request: ContainerExecRequest): EngineResult<EelProcess> =
      throw AssertionError("Unexpected exec")
  }

  private fun container(providerId: EngineProviderId, shortId: String, name: String) =
    ContainerSnapshot(ContainerRef(providerId, shortId + "0".repeat(52)), name, ContainerState.RUNNING, "alpine:latest")

  private val web = container(DOCKER_PROVIDER_ID, "a1b2c3d4e5f6", "web")

  private fun tab(environment: ContainerDeployEnvironment): ContainerFileChooserTab =
    ContainerFileChooserTab(
      environment,
      MachineSessions(ContainerEelMachines(scope, environment, failingStarter)),
      5.seconds,
      ContainerProgress { _, task -> task(); true },
    )

  private class MachineSessions(private val machines: ContainerEelMachines) : ContainerChooserSessions {
    override fun isConnected(descriptor: ContainerEelDescriptor): Boolean = machines.machine(descriptor)!!.isConnected

    override suspend fun connect(descriptor: ContainerEelDescriptor) {
      machines.machine(descriptor)!!.toEelApi(descriptor)
    }
  }

  private fun String.unix(): String = replace("//docker.ij/", "/\$docker.ij/").replace("//podman.ij/", "/\$podman.ij/")

  @Test
  fun `the containers of the detected connections have the key in their root path`(): Unit = timeoutRunBlocking {
    val docker = docker("desktop-linux") { EngineResult.Success(ListingOperations(listOf(web))) }
    val podman = podman("podman-machine-default-root") {
      EngineResult.Success(ListingOperations(listOf(container(PODMAN_PROVIDER_ID, "fedcba987654", "api"))))
    }
    val tab = tab(environment(listOf(docker, podman)))

    val roots = tab.getRoots()

    assertEquals(
      listOf("/\$podman.ij/fedcba987654@c~local-podman-machine-default-root", "/\$docker.ij/a1b2c3d4e5f6@c~local-desktop-linux"),
      roots.map { it.id.unix() },
    )
    assertEquals(listOf("Podman (podman-machine-default-root)", "Docker (desktop-linux)"), roots.map { it.presentation.comment })
    assertEquals(
      listOf(DOCKER_PROVIDER_ID to key("local-desktop-linux"), PODMAN_PROVIDER_ID to key("local-podman-machine-default-root")),
      tab.connectionStatuses().map { it.providerId to it.connectionKey },
    )
    assertTrue(roots.all { ContainerEelRoots.descriptorOfPath(it.id) != null })
  }

  @Test
  fun `a context with an uppercase letter has the escaped form in the root path`(): Unit = timeoutRunBlocking {
    val docker = docker("Desk Top") { EngineResult.Success(ListingOperations(listOf(web))) }

    val root = tab(environment(listOf(docker))).getRoots().single()

    assertEquals("/\$docker.ij/a1b2c3d4e5f6@c~local-~44esk~20~54op", root.id.unix())
  }

  @Test
  fun `two saved connections to the same context list each container once`(): Unit = timeoutRunBlocking {
    val docker = docker("desktop-linux") { EngineResult.Success(ListingOperations(listOf(web))) }
    val saved = listOf(
      saved(DOCKER_PROVIDER_ID, "uuid-1", "First", mapOf("context" to "desktop-linux")),
      saved(DOCKER_PROVIDER_ID, "uuid-2", "Second", mapOf("context" to "desktop-linux")),
      saved(DOCKER_PROVIDER_ID, "uuid-3", "Without a context"),
    )
    val tab = tab(environment(listOf(docker), saved))

    val roots = tab.getRoots()

    assertEquals(listOf("/\$docker.ij/a1b2c3d4e5f6@c~local-desktop-linux"), roots.map { it.id.unix() })
    assertEquals(listOf("First"), roots.map { it.presentation.comment })
    assertEquals(1, tab.connectionStatuses().size)
    assertEquals(1, docker.connectionsWithOperations.size)
  }

  @Test
  fun `a slow engine does not delay the listing of another engine`(): Unit = timeoutRunBlocking {
    val podmanListed = CompletableDeferred<Unit>()
    val docker = docker { EngineResult.Success(ListingOperations(listOf(web))) }
    docker.answer = { _, _ -> podmanListed.await(); EngineResult.Success("d") }
    val podman = podman("p") {
      EngineResult.Success(ListingOperations(listOf(container(PODMAN_PROVIDER_ID, "fedcba987654", "api"))) { podmanListed.complete(Unit) })
    }

    val roots = tab(environment(listOf(docker, podman))).getRoots()

    assertEquals(listOf("api", "web"), roots.map { it.presentation.presentableName })
  }

  @Test
  fun `an absent tool gives the text that no engine is found`(): Unit = timeoutRunBlocking {
    val docker = docker()
    docker.answer = { _, _ -> absent }
    val tab = tab(environment(listOf(docker)))

    assertEquals(emptyList<Any>(), tab.getRoots())

    assertEquals(emptyList<ContainerConnectionStatus>(), tab.connectionStatuses())
    assertEquals(ContainerEngineEelBundle.message("file.chooser.no.connections"), tab.getNoEntriesText())
  }

  @Test
  fun `a tool that gave no answer and nothing saved give the text that the engines are unavailable`(): Unit = timeoutRunBlocking {
    val docker = docker()
    docker.answer = { _, _ -> EngineResult.MissingPrerequisite("The tool did not answer in 20 seconds.") }
    val tab = tab(environment(listOf(docker)))

    assertEquals(emptyList<Any>(), tab.getRoots())

    assertEquals(ContainerEngineEelBundle.message("file.chooser.engines.unavailable"), tab.getNoEntriesText())
  }

  @Test
  fun `a saved connection without a context and without a tool default gives a failed status and no listing`(): Unit = timeoutRunBlocking {
    val docker = docker()
    docker.answer = { _, _ -> EngineResult.Failure(1, "boom") }
    val saved = listOf(saved(DOCKER_PROVIDER_ID, "uuid-1", "My Docker"))
    val tab = tab(environment(listOf(docker), saved))

    assertEquals(emptyList<Any>(), tab.getRoots())

    val status = tab.connectionStatuses().single()
    assertEquals(DOCKER_PROVIDER_ID, status.providerId)
    assertEquals(key("local"), status.connectionKey)
    assertEquals("My Docker", status.connectionName)
    assertEquals("Engine failed", status.failure?.summary)
    assertEquals(emptyList<EngineConnection>(), docker.connectionsWithOperations)
    assertEquals(ContainerEngineEelBundle.message("file.chooser.engines.unavailable"), tab.getNoEntriesText())
  }

  @Test
  fun `the statuses and the infos carry the provider when two providers have the same key`(): Unit = timeoutRunBlocking {
    val docker = docker()
    docker.answer = { _, _ -> EngineResult.Failure(1, "boom") }
    val podmanContainer = container(PODMAN_PROVIDER_ID, "fedcba987654", "api")
    val stopped = container(PODMAN_PROVIDER_ID, "111111111111", "old").copy(state = ContainerState.NOT_RUNNING)
    val podman = podman(current = null) { EngineResult.Success(ListingOperations(listOf(podmanContainer, stopped))) }
    val saved = listOf(saved(DOCKER_PROVIDER_ID, "uuid-1", "My Docker"))
    val tab = tab(environment(listOf(docker, podman), saved))

    val roots = tab.getRoots()

    assertEquals(
      listOf(PODMAN_PROVIDER_ID to key("local"), DOCKER_PROVIDER_ID to key("local")),
      tab.connectionStatuses().map { it.providerId to it.connectionKey },
    )
    assertEquals(PODMAN_PROVIDER_ID, tab.rootInfoOf(roots.first { it.presentation.presentableName == "api" }.id)?.providerId)
    assertEquals(listOf(PODMAN_PROVIDER_ID), tab.stoppedContainers().map { it.providerId })
  }

  @Test
  fun `the filtered roots of a path whose key the listing does not have give its root`(): Unit = timeoutRunBlocking {
    val other = container(DOCKER_PROVIDER_ID, "a1b2c3d4e5f6", "web")
    val docker = docker("desktop-linux") { EngineResult.Success(ListingOperations(listOf(other))) }
    val tab = tab(environment(listOf(docker)))
    val root = ContainerEelRoots.descriptorOf(DOCKER_PROVIDER_ID, other.ref.nativeKey, key("local-other"))!!.rootPathString

    // The listing has the context desktop-linux. The path has the context other.
    assertEquals(listOf("/\$docker.ij/a1b2c3d4e5f6@c~local-desktop-linux"), tab.getRoots().map { it.id.unix() })
    val roots = tab.getFilteredRoots(Path.of(root, "src"))

    assertEquals(listOf(root), roots.map { it.id })
    assertEquals("web", roots.single().presentation.presentableName)
    assertEquals(mapOf("context" to "other"), docker.connectionsWithOperations.last().parameters)
  }

  @Test
  fun `a stored path with a local key mounts without a saved connection`(): Unit = timeoutRunBlocking {
    val operations = RecordingOperations(EngineResult.Success(snapshot(DOCKER_PROVIDER_ID, ContainerState.RUNNING)))
    val docker = docker { EngineResult.Success(operations) }
    val session = FakeSession()
    val environment = environment(listOf(docker))
    val tab = tab(environment)
    val descriptor = ContainerEelRoots.descriptorOf(DOCKER_PROVIDER_ID, FULL_ID, key("local-desktop-linux"))!!
    val machine = ContainerEelMachines(scope, environment, shellOpeningStarter { session.session }).machine(descriptor)!!

    assertTrue(tab.ownsPath(Path.of(descriptor.rootPathString)))
    machine.toEelApi(descriptor)

    assertTrue(machine.isConnected)
    assertEquals(0, docker.calls.size)
  }

  // endregion
}
