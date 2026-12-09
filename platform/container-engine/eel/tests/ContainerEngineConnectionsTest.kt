// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.icons.AllIcons
import com.intellij.platform.containerEngine.ContainerExecRequest
import com.intellij.platform.containerEngine.ContainerOperations
import com.intellij.platform.containerEngine.ContainerRef
import com.intellij.platform.containerEngine.ContainerSnapshot
import com.intellij.platform.containerEngine.ContainerState
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineConnectionKey
import com.intellij.platform.containerEngine.EngineProvider
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.docker.DOCKER_PROVIDER_ID
import com.intellij.platform.containerEngine.eel.ContainerEelDescriptor
import com.intellij.platform.containerEngine.eel.impl.ContainerEelUnavailableException.Reason
import com.intellij.platform.containerEngine.inDisplayOrder
import com.intellij.platform.containerEngine.podman.PODMAN_PROVIDER_ID
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelProcess
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

/** The engines of the providers, the resolution of a key, and the "Containers" tab with the current context of each engine. */
class ContainerEngineConnectionsTest {
  private val scope = CoroutineScope(Job())

  @AfterEach
  fun tearDown() {
    scope.cancel()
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

    override fun connectionParameters(context: String?, executable: String?): Map<String, String> =
      buildMap {
        if (!executable.isNullOrBlank()) put("executable", executable)
        if (!context.isNullOrBlank()) put(contextKey, context)
      }

    override suspend fun toolDefaultContext(accessEnvironment: EelDescriptor, parameters: Map<String, String>): EngineResult<String?> {
      calls += accessEnvironment to parameters
      return answer(accessEnvironment, parameters)
    }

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

  private fun environment(
    providers: List<EngineProvider>,
    executables: Map<EngineProviderId, String> = emptyMap(),
    cache: ToolDefaultCache = ToolDefaultCache(scope),
  ) = DiscoveringContainerDeployEnvironment({ providers }, { executables }, { cache })

  private suspend fun ScriptedProvider.awaitCallCount(count: Int) {
    withTimeout(5.seconds) { while (calls.size < count) delay(5) }
  }

  private suspend fun ContainerDeployEnvironment.engines(): List<LocalEngine> =
    listEngines(5.seconds) { }.map { it.first }

  private fun List<LocalEngine>.summary(): List<String> =
    map { "${it.provider.id}:${it.key}:${it.connection.name}" }

  private fun key(value: String) = EngineConnectionKey(value)

  private val absent = EngineResult.MissingPrerequisite("no tool", isExecutableAbsent = true)

  // region The engines

  @Test
  fun `each provider gives one engine with the current context of its tool`(): Unit = timeoutRunBlocking {
    val docker = docker("desktop-linux")
    val podman = podman("podman-machine-default-root")

    val engines = environment(listOf(docker, podman)).engines()

    assertEquals(
      listOf(
        "docker:local-desktop-linux:Docker · desktop-linux",
        "podman:local-podman-machine-default-root:Podman · podman-machine-default-root",
      ),
      engines.summary(),
    )
    assertEquals(listOf("desktop-linux", "podman-machine-default-root"), engines.map { it.context })
    assertEquals(mapOf("context" to "desktop-linux"), engines[0].connection.parameters)
    assertEquals(mapOf("connection" to "podman-machine-default-root"), engines[1].connection.parameters)
    assertEquals("local-desktop-linux", engines[0].key.value)
    assertTrue(engines.all { it.connection.accessEnvironment == LocalEelDescriptor && it.failure == null })
    // The number of CLI calls: one call of the tool default for each provider.
    assertEquals(listOf<Pair<EelDescriptor, Map<String, String>>>(LocalEelDescriptor to emptyMap()), docker.calls)
    assertEquals(1, podman.calls.size)
  }

  @Test
  fun `the native engine of Podman gives the key without a context`(): Unit = timeoutRunBlocking {
    val engines = environment(listOf(podman(current = null))).engines()

    assertEquals(listOf("podman:local:Podman"), engines.summary())
    assertNull(engines.single().context)
    assertEquals(emptyMap<String, String>(), engines.single().connection.parameters)
  }

  @Test
  fun `the custom executable goes to the tool and to the connection, and a new path makes a new call`(): Unit = timeoutRunBlocking {
    val docker = docker("desktop-linux")
    val executables = mutableMapOf<EngineProviderId, String>()
    val cache = ToolDefaultCache(scope)
    val environment = DiscoveringContainerDeployEnvironment({ listOf(docker) }, { executables.toMap() }, { cache })

    executables[DOCKER_PROVIDER_ID] = "/opt/docker"
    val custom = environment.engines().single()
    environment.engines()
    executables[DOCKER_PROVIDER_ID] = "/other/docker"
    val other = environment.engines().single()

    assertEquals(mapOf("executable" to "/opt/docker", "context" to "desktop-linux"), custom.connection.parameters)
    assertEquals(mapOf("executable" to "/other/docker", "context" to "desktop-linux"), other.connection.parameters)
    // The second call reuses the cached answer. The new path has its own entry.
    assertEquals(listOf(mapOf("executable" to "/opt/docker"), mapOf("executable" to "/other/docker")), docker.calls.map { it.second })
  }

  @Test
  fun `an absent tool gives no engine`(): Unit = timeoutRunBlocking {
    val docker = docker()
    docker.answer = { _, _ -> absent }
    val podman = podman("p")

    val engines = environment(listOf(docker, podman)).engines()

    assertEquals(listOf("podman:local-p:Podman · p"), engines.summary())
  }

  @Test
  fun `a tool that gave no answer gives a failed engine without a context`(): Unit = timeoutRunBlocking {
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

      val engine = environment(listOf(docker)).listEngines(100.milliseconds) { }.single().first

      assertNotNull(engine.failure)
      assertNull(engine.context)
      assertEquals("local", engine.key.value)
      assertEquals("Docker", engine.connection.name)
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

    val engines = environment(listOf(docker, podman)).engines()

    assertEquals(listOf("docker:local-a:Docker · a", "podman:local-b:Podman · b"), engines.summary())
  }

  @Test
  fun `a listing starts as soon as the tool default of its own engine is known`(): Unit = timeoutRunBlocking {
    val podmanListed = CompletableDeferred<Unit>()
    val docker = docker()
    val podman = podman("p")
    // The tool default of Docker waits for the end of the listing of Podman. A listing that waits for all tool defaults never ends.
    docker.answer = { _, _ -> podmanListed.await(); EngineResult.Success("d") }
    val environment = environment(listOf(docker, podman))

    val listing = environment.listEngines(5.seconds) { engine ->
      if (engine.provider.id == PODMAN_PROVIDER_ID) podmanListed.complete(Unit)
    }

    assertEquals(listOf("docker:local-d:Docker · d", "podman:local-p:Podman · p"), listing.map { it.first }.summary())
  }

  @Test
  fun `a tool default is reused for 10 seconds and then refreshed in the background`(): Unit = timeoutRunBlocking {
    val time = TestTimeSource()
    val cache = ToolDefaultCache(scope, time)
    val docker = docker("desktop-linux")
    val environment = environment(listOf(docker), cache = cache)

    environment.engines()
    time += 9.seconds
    environment.engines()
    assertEquals(1, docker.calls.size)

    time += 2.seconds
    environment.engines()
    cache.awaitCalls()
    // One call at the start and one background refresh after the TTL.
    assertEquals(2, docker.calls.size)
  }

  @Test
  fun `an expired tool default is used at once while a hanging call refreshes it`(): Unit = timeoutRunBlocking {
    val time = TestTimeSource()
    val cache = ToolDefaultCache(scope, time)
    val docker = docker("desktop-linux")
    val environment = environment(listOf(docker), cache = cache)
    environment.engines()
    val gate = CompletableDeferred<EngineResult<String?>>()
    docker.answer = { _, _ -> gate.await() }
    time += 11.seconds

    val during = environment.engines()
    docker.awaitCallCount(2)
    // A listing during the refresh makes no other call.
    environment.engines()

    assertEquals(listOf("docker:local-desktop-linux:Docker · desktop-linux"), during.summary())
    // The first call and the one refresh. The listing during the refresh made no other call.
    assertEquals(2, docker.calls.size)
    gate.complete(EngineResult.Success("other"))
    cache.awaitCalls()
    assertEquals(listOf("docker:local-other:Docker · other"), environment.engines().summary())
  }

  @Test
  fun `two concurrent listings make one call of the tool`(): Unit = timeoutRunBlocking {
    val docker = docker()
    val gate = CompletableDeferred<Unit>()
    docker.answer = { _, _ -> gate.await(); EngineResult.Success("desktop-linux") }
    val environment = environment(listOf(docker))

    val first = async { environment.engines() }
    val second = async { environment.engines() }
    docker.awaitCallCount(1)
    delay(50)
    gate.complete(Unit)

    assertEquals(listOf("docker:local-desktop-linux:Docker · desktop-linux"), first.await().summary())
    assertEquals(listOf("docker:local-desktop-linux:Docker · desktop-linux"), second.await().summary())
    assertEquals(1, docker.calls.size)
  }

  @Test
  fun `a failed call after a success keeps the key, the order and the engines`(): Unit = timeoutRunBlocking {
    val time = TestTimeSource()
    val cache = ToolDefaultCache(scope, time)
    val docker = docker("desktop-linux")
    val podman = podman("p")
    val environment = environment(listOf(docker, podman), cache = cache)
    val before = environment.listEngines(5.seconds) { }

    docker.answer = { _, _ -> EngineResult.Failure(1, "boom") }
    podman.answer = { _, _ -> awaitCancellation() }
    time += 11.seconds
    val after = environment.listEngines(100.milliseconds) { }
    cache.awaitCalls()
    val again = environment.listEngines(100.milliseconds) { }

    val expected = listOf("docker:local-desktop-linux:Docker · desktop-linux", "podman:local-p:Podman · p")
    assertEquals(before.map { it.first }.summary(), after.map { it.first }.summary())
    assertEquals(expected, after.map { it.first }.summary())
    assertEquals(expected, again.map { it.first }.summary())
    assertTrue(again.all { it.first.failure == null })
    // The first call and one failed refresh. The failed refresh restarts the TTL, so the next listing makes no call.
    assertEquals(2, docker.calls.size)
  }

  @Test
  fun `a failed refresh restarts the TTL, so a failing tool is called once for each TTL`(): Unit = timeoutRunBlocking {
    val time = TestTimeSource()
    val cache = ToolDefaultCache(scope, time)
    val docker = docker("desktop-linux")
    val environment = environment(listOf(docker), cache = cache)
    environment.engines()
    docker.answer = { _, _ -> EngineResult.Failure(1, "boom") }
    time += 11.seconds

    // The refresh fails. The listing keeps the last good value.
    assertEquals(listOf("docker:local-desktop-linux:Docker · desktop-linux"), environment.engines().summary())
    cache.awaitCalls()
    assertEquals(2, docker.calls.size)

    time += 9.seconds
    environment.engines()
    environment.engines()
    cache.awaitCalls()
    assertEquals(2, docker.calls.size)

    time += 2.seconds
    assertEquals(listOf("docker:local-desktop-linux:Docker · desktop-linux"), environment.engines().summary())
    cache.awaitCalls()
    assertEquals(3, docker.calls.size)
  }

  @Test
  fun `an absent tool ends the last known tool default`(): Unit = timeoutRunBlocking {
    val time = TestTimeSource()
    val cache = ToolDefaultCache(scope, time)
    val docker = docker("desktop-linux")
    val environment = environment(listOf(docker), cache = cache)
    assertEquals(1, environment.engines().size)

    docker.answer = { _, _ -> absent }
    time += 11.seconds
    assertEquals(1, environment.engines().size)
    cache.awaitCalls()

    assertEquals(emptyList<LocalEngine>(), environment.engines())
  }

  @Test
  fun `the engines come in the order of Docker, Podman, and the other providers by display name`(): Unit = timeoutRunBlocking {
    val ids = listOf("zulu", "podman", "alpha", "mike", "docker", "bravo")
    val providers = ids.map { name -> ScriptedProvider(EngineProviderId(name), "c", name, { _, _ -> EngineResult.Success("x") }) }

    val engines = environment(providers).engines()

    assertEquals(listOf("docker", "podman", "alpha", "bravo", "mike", "zulu"), engines.map { it.provider.id.value })
  }

  @Test
  fun `the first providers of the order have the IDs of the Docker and Podman modules`() {
    val providers = listOf(PODMAN_PROVIDER_ID, DOCKER_PROVIDER_ID).map {
      ScriptedProvider(it, "c", "zulu ${it.value}", { _, _ -> EngineResult.Success("x") })
    } + ScriptedProvider(EngineProviderId("alpha"), "c", "alpha", { _, _ -> EngineResult.Success("x") })

    assertEquals(listOf(DOCKER_PROVIDER_ID, PODMAN_PROVIDER_ID, EngineProviderId("alpha")), providers.inDisplayOrder().map { it.id })
  }

  @Test
  fun `each engine resolves to an equal connection`(): Unit = timeoutRunBlocking {
    val docker = docker("desktop-linux")
    val podman = podman()
    val environment = environment(listOf(docker, podman), mapOf(DOCKER_PROVIDER_ID to "/opt/docker"))

    for (engine in environment.engines()) {
      val resolved = environment.resolveConnection(engine.provider.id, engine.key)

      assertEquals(engine.connection, resolved, engine.key.value)
    }
  }

  @Test
  fun `a failure without an earlier success is kept for one TTL and then the tool is called again`(): Unit = timeoutRunBlocking {
    val time = TestTimeSource()
    val docker = docker()
    docker.answer = { _, _ -> EngineResult.Failure(1, "boom") }
    val environment = environment(listOf(docker), cache = ToolDefaultCache(scope, time))

    val first = environment.listEngines(5.seconds) { }.single().first
    time += 3.seconds
    val second = environment.listEngines(5.seconds) { }.single().first
    time += 6.seconds
    val third = environment.listEngines(5.seconds) { }.single().first

    // Two listings in one TTL make one call, and both give the failure.
    assertEquals(1, docker.calls.size)
    assertNotNull(first.failure)
    assertEquals(first.failure?.text, second.failure?.text)
    assertEquals(first.failure?.text, third.failure?.text)

    time += 2.seconds
    docker.answer = { _, _ -> EngineResult.Success("desktop-linux") }
    assertEquals(listOf("docker:local-desktop-linux:Docker · desktop-linux"), environment.engines().summary())
    // The call after the TTL started again, and its success replaced the failure.
    assertEquals(2, docker.calls.size)
    environment.engines()
    assertEquals(2, docker.calls.size)
  }

  @Test
  fun `a repeated failure restarts the time of the kept failure`(): Unit = timeoutRunBlocking {
    val time = TestTimeSource()
    val docker = docker()
    docker.answer = { _, _ -> EngineResult.Failure(1, "boom") }
    val environment = environment(listOf(docker), cache = ToolDefaultCache(scope, time))

    environment.engines()
    time += 11.seconds
    environment.engines()
    time += 9.seconds
    environment.engines()

    assertEquals(2, docker.calls.size)
  }

  @Test
  fun `an absent tool is kept for one TTL too`(): Unit = timeoutRunBlocking {
    val time = TestTimeSource()
    val docker = docker()
    docker.answer = { _, _ -> absent }
    val environment = environment(listOf(docker), cache = ToolDefaultCache(scope, time))

    assertEquals(emptyList<LocalEngine>(), environment.engines())
    time += 5.seconds
    assertEquals(emptyList<LocalEngine>(), environment.engines())
    assertEquals(1, docker.calls.size)
    time += 6.seconds
    environment.engines()
    assertEquals(2, docker.calls.size)
  }

  @Test
  fun `the changes give a value only when a refresh gives another context`(): Unit = timeoutRunBlocking {
    val time = TestTimeSource()
    val cache = ToolDefaultCache(scope, time)
    val docker = docker("a")
    val environment = environment(listOf(docker), cache = cache)
    val changes = Channel<Unit>(Channel.UNLIMITED)
    val collector = launch(start = CoroutineStart.UNDISPATCHED) { cache.changes.collect { changes.send(Unit) } }

    // The first answer is no change.
    environment.engines()
    // A refresh with an equal answer is no change.
    time += 11.seconds
    environment.engines()
    cache.awaitCalls()
    // A failed refresh is no change.
    docker.answer = { _, _ -> EngineResult.Failure(1, "boom") }
    time += 11.seconds
    environment.engines()
    cache.awaitCalls()
    delay(50)
    assertTrue(changes.tryReceive().isFailure)

    docker.answer = { _, _ -> EngineResult.Success("b") }
    time += 11.seconds
    // The listing that starts the refresh still gets the old context.
    assertEquals(listOf("docker:local-a:Docker · a"), environment.engines().summary())
    cache.awaitCalls()
    withTimeout(5.seconds) { changes.receive() }
    assertEquals(listOf("docker:local-b:Docker · b"), environment.engines().summary())
    delay(50)
    assertTrue(changes.tryReceive().isFailure)
    collector.cancelAndJoin()
  }

  @Test
  fun `a refresh that finds the tool absent removes the answer and gives a value of the changes`(): Unit = timeoutRunBlocking {
    val time = TestTimeSource()
    val cache = ToolDefaultCache(scope, time)
    val docker = docker("a")
    val environment = environment(listOf(docker), cache = cache)
    val changes = Channel<Unit>(Channel.UNLIMITED)
    val collector = launch(start = CoroutineStart.UNDISPATCHED) { cache.changes.collect { changes.send(Unit) } }
    environment.engines()
    docker.answer = { _, _ -> absent }
    time += 11.seconds

    environment.engines()
    cache.awaitCalls()

    withTimeout(5.seconds) { changes.receive() }
    assertEquals(emptyList<LocalEngine>(), environment.engines())
    collector.cancelAndJoin()
  }

  @Test
  fun `a retry drops the kept failure of its provider, and a known answer stays`(): Unit = timeoutRunBlocking {
    val docker = docker()
    val podman = podman("p")
    docker.answer = { _, _ -> EngineResult.Failure(1, "boom") }
    val environment = environment(listOf(docker, podman), cache = ToolDefaultCache(scope, TestTimeSource()))

    environment.engines()
    environment.engines()
    // The kept failure answers a plain listing within the TTL.
    assertEquals(1, docker.calls.size)

    environment.retryToolDefault(PODMAN_PROVIDER_ID)
    environment.engines()
    assertEquals(1, docker.calls.size)
    assertEquals(1, podman.calls.size)

    environment.retryToolDefault(DOCKER_PROVIDER_ID)
    environment.engines()
    assertEquals(2, docker.calls.size)
    assertEquals(1, podman.calls.size)
  }

  @Test
  fun `an expand of the failed engine root is a retry that calls the tool again`(): Unit = timeoutRunBlocking {
    val docker = docker(operations = { EngineResult.Success(ListingOperations(emptyList())) })
    docker.answer = { _, _ -> EngineResult.Failure(1, "boom") }
    val tab = tab(environment(listOf(docker), cache = ToolDefaultCache(scope, TestTimeSource())))

    val failed = tab.getRoots().single()
    tab.getRoots()
    // A plain refresh within the TTL shows the kept failure.
    assertEquals(1, docker.calls.size)

    assertNull(tab.mountVirtualRoot(failed))
    docker.answer = { _, _ -> EngineResult.Success("desktop-linux") }
    tab.getRoots()

    assertEquals(2, docker.calls.size)
  }

  @Test
  fun `the environment gives the changes of its cache`(): Unit = timeoutRunBlocking {
    val time = TestTimeSource()
    val cache = ToolDefaultCache(scope, time)
    val docker = docker("a")
    val environment = environment(listOf(docker), cache = cache)
    val changes = Channel<Unit>(Channel.UNLIMITED)
    val collector = launch(start = CoroutineStart.UNDISPATCHED) { environment.toolDefaultChanges.collect { changes.send(Unit) } }
    environment.engines()
    docker.answer = { _, _ -> EngineResult.Success("b") }
    time += 11.seconds

    environment.engines()
    cache.awaitCalls()

    withTimeout(5.seconds) { changes.receive() }
    collector.cancelAndJoin()
  }

  // endregion
  // region The resolution of a key

  @Test
  fun `a local key resolves with the context of the key and without a call of the tool`(): Unit = timeoutRunBlocking {
    val docker = docker("another")
    val podman = podman()
    val environment = environment(listOf(docker, podman))

    val named = environment.resolveConnection(DOCKER_PROVIDER_ID, key("local-desktop-linux"))!!
    val nameless = environment.resolveConnection(PODMAN_PROVIDER_ID, key("local"))!!

    assertEquals(
      EngineConnection("Docker · desktop-linux", DOCKER_PROVIDER_ID, LocalEelDescriptor, mapOf("context" to "desktop-linux")),
      named,
    )
    assertEquals(EngineConnection("Podman", PODMAN_PROVIDER_ID, LocalEelDescriptor, emptyMap()), nameless)
    assertEquals(0, docker.calls.size + podman.calls.size)
  }

  @Test
  fun `a local key resolves with the custom executable of its provider`(): Unit = timeoutRunBlocking {
    val environment = environment(listOf(docker(), podman()), mapOf(DOCKER_PROVIDER_ID to "/opt/docker"))

    val docker = environment.resolveConnection(DOCKER_PROVIDER_ID, key("local-colima"))!!
    val podman = environment.resolveConnection(PODMAN_PROVIDER_ID, key("local"))!!

    assertEquals(mapOf("executable" to "/opt/docker", "context" to "colima"), docker.parameters)
    assertEquals(emptyMap<String, String>(), podman.parameters)
  }

  @Test
  fun `a key of another environment resolves to no engine`(): Unit = timeoutRunBlocking {
    val docker = docker()
    val environment = environment(listOf(docker))

    assertNull(environment.resolveConnection(DOCKER_PROVIDER_ID, key("env-ba7816bf8f01-wsl-default")))
    assertNull(environment.resolveConnection(DOCKER_PROVIDER_ID, key("env-ba7816bf8f01")))
    assertEquals(0, docker.calls.size)
  }

  @Test
  fun `a path with a key of another environment gives the text that the engine is not found`(): Unit = timeoutRunBlocking {
    val docker = docker()
    val descriptor = ContainerEelRoots.descriptorOf(DOCKER_PROVIDER_ID, FULL_ID, key("env-ba7816bf8f01-wsl-default"))!!

    val error = assertThrows<ContainerEelUnavailableException> { resolveContainer(descriptor, environment(listOf(docker))) }

    assertEquals(Reason.CONNECTION_NOT_FOUND, error.reason)
    assertEquals("The IDE cannot find the container engine of this path.", error.localizedMessage)
    assertEquals("Engine not found", error.failure.summary)
    assertEquals(0, docker.calls.size)
  }

  @Test
  fun `the old form with the record ID of an earlier build does not resolve and its failure shows no ID`(): Unit = timeoutRunBlocking {
    val uuid = "3f2a9c1e-0b7d-4e8a-9c6f-1d2e3f4a5b6c"
    val docker = docker()
    val environment = environment(listOf(docker))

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
    assertEquals("The IDE does not support the container engine docker.", error.localizedMessage)
  }

  @Test
  fun `a stored path keeps its own context when the current context is another one`(): Unit = timeoutRunBlocking {
    val operations = RecordingOperations(EngineResult.Success(snapshot(DOCKER_PROVIDER_ID, ContainerState.RUNNING)))
    val docker = docker("other") { EngineResult.Success(operations) }
    val descriptor = ContainerEelRoots.descriptorOf(DOCKER_PROVIDER_ID, FULL_ID, key("local-desktop-linux"))!!

    val target = resolveDeployTarget(descriptor, environment(listOf(docker), mapOf(DOCKER_PROVIDER_ID to "/opt/docker")))

    assertEquals(mapOf("executable" to "/opt/docker", "context" to "desktop-linux"), docker.connectionsWithOperations.single().parameters)
    assertEquals("Docker · desktop-linux", target.connection.name)
    assertEquals(0, docker.calls.size)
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
  fun `the containers of the engines have the key in their root path`(): Unit = timeoutRunBlocking {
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
    assertEquals(
      listOf("Podman · podman-machine-default-root", "Docker · desktop-linux"),
      roots.map { it.presentation.comment },
    )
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
  fun `the statuses and the infos carry the provider when two providers have the same key`(): Unit = timeoutRunBlocking {
    val docker = docker()
    docker.answer = { _, _ -> EngineResult.Failure(1, "boom") }
    val podmanContainer = container(PODMAN_PROVIDER_ID, "fedcba987654", "api")
    val stopped = container(PODMAN_PROVIDER_ID, "111111111111", "old").copy(state = ContainerState.NOT_RUNNING)
    val podman = podman(current = null) { EngineResult.Success(ListingOperations(listOf(podmanContainer, stopped))) }
    val tab = tab(environment(listOf(docker, podman)))

    val roots = tab.getRoots()

    assertEquals(
      listOf(DOCKER_PROVIDER_ID to key("local"), PODMAN_PROVIDER_ID to key("local")),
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
  fun `an engine whose tool failed gives a failed root with the engine name and the summary alone`(): Unit = timeoutRunBlocking {
    val docker = docker()
    docker.answer = { _, _ -> EngineResult.Failure(1, "boom") }
    val tab = tab(environment(listOf(docker)))

    val root = tab.getRoots().single()

    assertEquals("container-engine:docker", root.id)
    assertEquals("Docker", root.presentation.presentableName)
    assertSame(AllIcons.General.Warning, root.presentation.icon)
    assertEquals("CLI failed", root.presentation.comment)
    assertNull(root.path)
    assertNull(ContainerEelRoots.descriptorOfPath(root.id))
    assertEquals(listOf("CLI failed"), tab.connectionStatuses().map { it.failure?.summary })
    assertNull(tab.connectionStatuses().single().context)
  }

  @Test
  fun `an engine that cannot list gives a failed root with its context after the containers and a new load is the retry`(): Unit =
    timeoutRunBlocking {
      var dockerResult: EngineResult<List<ContainerSnapshot>> = EngineResult.Failure(1, "Cannot connect to the Docker daemon")
      val docker = docker("desktop-linux") { EngineResult.Success(ScriptedListing { dockerResult }) }
      val podman = podman("p") { EngineResult.Success(ListingOperations(listOf(container(PODMAN_PROVIDER_ID, "fedcba987654", "api")))) }
      val environment = environment(listOf(docker, podman))
      val tab = ContainerFileChooserTab(
        environment,
        MachineSessions(ContainerEelMachines(scope, environment, failingStarter)),
        5.seconds,
        ContainerProgress { _, _ -> throw AssertionError("Unexpected progress") },
      )

      val roots = tab.getRoots()

      assertEquals(listOf("api", "Docker"), roots.map { it.presentation.presentableName })
      val failed = roots.last()
      assertEquals("container-engine:docker", failed.id)
      assertSame(AllIcons.General.Warning, failed.presentation.icon)
      assertEquals("desktop-linux · CLI failed", failed.presentation.comment)
      assertEquals("desktop-linux", tab.connectionStatuses().first().context)
      assertEquals("Docker", tab.connectionStatuses().first().engineName)
      assertEquals("Docker · desktop-linux", tab.connectionStatuses().first().connectionName)

      // An expand of the failed root mounts nothing. The chooser loads the roots again.
      assertNull(tab.mountVirtualRoot(failed))
      dockerResult = EngineResult.Success(listOf(web))
      assertEquals(listOf("api", "web"), tab.getRoots().map { it.presentation.presentableName })
    }

  @Test
  fun `the grey text of a container has one form`(): Unit = timeoutRunBlocking {
    val stopped = container(DOCKER_PROVIDER_ID, "0f0f0f0f0f0f", "old").copy(state = ContainerState.NOT_RUNNING)
    val docker = docker("desktop-linux") { EngineResult.Success(ListingOperations(listOf(web, stopped))) }
    val sessions = object : ContainerChooserSessions {
      override fun isConnected(descriptor: ContainerEelDescriptor): Boolean = false

      override suspend fun connect(descriptor: ContainerEelDescriptor) {
        throw ContainerEelUnavailableException(Reason.FAILURE, "The deployment failed", null)
      }
    }
    val environment = environment(listOf(docker))
    val tab = ContainerFileChooserTab(environment, sessions, 5.seconds, ContainerProgress { _, task -> task(); true })

    val roots = tab.getRoots()
    assertEquals(
      listOf("Docker · desktop-linux · Stopped", "Docker · desktop-linux"),
      roots.map { it.presentation.comment },
    )

    assertNull(tab.mountVirtualRoot(roots.last()))
    assertEquals(
      listOf("Docker · desktop-linux · Stopped", "Docker · desktop-linux · Engine failed"),
      tab.getRoots().map { it.presentation.comment },
    )
  }

  private class ScriptedListing(private val result: () -> EngineResult<List<ContainerSnapshot>>) : ContainerOperations {
    override suspend fun list(): EngineResult<List<ContainerSnapshot>> = result()

    override suspend fun inspect(container: ContainerRef): EngineResult<ContainerSnapshot> = throw AssertionError("Unexpected inspect")

    override suspend fun exec(container: ContainerRef, request: ContainerExecRequest): EngineResult<EelProcess> =
      throw AssertionError("Unexpected exec")
  }

  @Test
  fun `a stored path with a local key mounts`(): Unit = timeoutRunBlocking {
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
