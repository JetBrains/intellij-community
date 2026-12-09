// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.platform.containerEngine.ContainerExecRequest
import com.intellij.platform.containerEngine.ContainerOperations
import com.intellij.platform.containerEngine.ContainerRef
import com.intellij.platform.containerEngine.ContainerSnapshot
import com.intellij.platform.containerEngine.ContainerState
import com.intellij.platform.containerEngine.EngineCliLauncher
import com.intellij.platform.containerEngine.EngineCliOutput
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineConnectionKey
import com.intellij.platform.containerEngine.EngineProvider
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.EelProcess
import com.intellij.platform.ijent.IjentPosixApi
import com.intellij.platform.ijent.IjentSession
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import java.lang.reflect.Proxy
import kotlin.time.Duration

internal const val FULL_ID: String = "d0396f2b21d49647b0db5d413b5ea0ce3f871c580ba44feaa5ec1cb43b117795"
internal const val SHORT_ID: String = "d0396f2b21d4"

/** The name of the connection that [connection] makes. */
internal const val CONNECTION_NAME: String = "Test engine"

/** The key of the connection that [connection] makes. A path of a test holds it. The key has the current form. */
internal val CONNECTION_KEY: EngineConnectionKey = EngineConnectionKey("local-test-engine")

private val NOT_KEY_CHARACTERS = Regex("[^a-z0-9]+")

/** The key of an engine connection of a test. It derives from the name: a name of other letters gives another key. */
internal val EngineConnection.key: EngineConnectionKey
  get() = EngineConnectionKey("local-" + name.lowercase().replace(NOT_KEY_CHARACTERS, "-"))

/** An access environment that the tests never reach. */
internal object FakeAccessEnvironment : EelDescriptor {
  override val name: String = "fake access environment"
  override val osFamily: EelOsFamily = EelOsFamily.Posix
}

internal fun connection(providerId: EngineProviderId, parameters: Map<String, String> = emptyMap()): EngineConnection =
  EngineConnection(CONNECTION_NAME, providerId, FakeAccessEnvironment, parameters)

internal fun snapshot(providerId: EngineProviderId, state: ContainerState, id: String = FULL_ID): ContainerSnapshot =
  ContainerSnapshot(ContainerRef(providerId, id), "ijpl-263058-test", state, "alpine:latest")

/** A process that fails on each call. The tests only compare it by identity. */
internal val fakeProcess: EelProcess = failingProxy()

/** Returns a proxy of [T] that fails on each call except `equals`, `hashCode` and `toString`. */
internal inline fun <reified T : Any> failingProxy(): T =
  Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { proxy, method, args ->
    when (method.name) {
      "equals" -> proxy === args?.get(0)
      "hashCode" -> System.identityHashCode(proxy)
      "toString" -> "fake ${T::class.java.simpleName}"
      else -> throw AssertionError("Unexpected call of ${method.name}")
    }
  } as T

/** A session that answers only [IjentSession.isRunning] and [IjentSession.getIjentInstance]. */
internal class FakeSession {
  @Volatile
  var isRunning: Boolean = true

  val api: IjentPosixApi = failingProxy()

  val session: IjentSession.Posix =
    Proxy.newProxyInstance(IjentSession.Posix::class.java.classLoader, arrayOf(IjentSession.Posix::class.java)) { proxy, method, args ->
      when (method.name) {
        "isRunning" -> isRunning
        "getIjentInstance" -> api
        "equals" -> proxy === args?.get(0)
        "hashCode" -> System.identityHashCode(proxy)
        "toString" -> "fake session"
        else -> throw AssertionError("Unexpected call of ${method.name}")
      }
    } as IjentSession.Posix
}

/** Records each call of [inspect] and [exec] in [calls] and answers with [inspectResult] and [execResult]. */
internal class RecordingOperations(
  @Volatile var inspectResult: EngineResult<ContainerSnapshot>,
  @Volatile var execResult: EngineResult<EelProcess> = EngineResult.Success(fakeProcess),
) : ContainerOperations {
  sealed interface Call {
    data class Inspect(val container: ContainerRef) : Call
    data class Exec(val container: ContainerRef, val request: ContainerExecRequest) : Call

    val isExec: Boolean
      get() = when (this) {
        is Inspect -> false
        is Exec -> true
      }
  }

  private val recorded = mutableListOf<Call>()

  val calls: List<Call> get() = synchronized(recorded) { recorded.toList() }

  override suspend fun list(): EngineResult<List<ContainerSnapshot>> = throw AssertionError("Unexpected list operation")

  override suspend fun inspect(container: ContainerRef): EngineResult<ContainerSnapshot> {
    synchronized(recorded) { recorded += Call.Inspect(container) }
    return inspectResult
  }

  override suspend fun exec(container: ContainerRef, request: ContainerExecRequest): EngineResult<EelProcess> {
    synchronized(recorded) { recorded += Call.Exec(container, request) }
    return execResult
  }
}

/** A provider whose [operations] gives [operationsResult]. It records each connection that it gets. */
internal class FakeProvider(
  override val id: EngineProviderId,
  @Volatile var operationsResult: suspend (EngineConnection) -> EngineResult<ContainerOperations>,
) : EngineProvider {
  override val displayName: String get() = "Fake ${id.value}"

  override suspend fun operations(connection: EngineConnection): EngineResult<ContainerOperations> = operationsResult(connection)
}

/**
 * An environment whose engines are [connections]. It calls no tool for the current context.
 * [resolveConnection] finds a connection by its provider and its key.
 * A connection without a provider in [providers] gets a provider that fails on each call.
 */
internal class FakeEnvironment(
  @Volatile var connections: List<EngineConnection>?,
  vararg providers: EngineProvider,
) : ContainerDeployEnvironment {
  private val providers = providers.toList()

  /** A test emits here to tell the tab that a tool default changed. */
  val toolDefaultChangeSignal = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

  override val toolDefaultChanges: Flow<Unit> get() = toolDefaultChangeSignal

  override suspend fun <R> listEngines(discoveryTimeout: Duration, listing: suspend (LocalEngine) -> R): List<Pair<LocalEngine, R>> =
    coroutineScope {
      val engines = connections.orEmpty().map { connection ->
        val provider = findProvider(connection.providerId) ?: FakeProvider(connection.providerId) { throw AssertionError("No provider") }
        LocalEngine(provider, null, connection, connection.key)
      }
      engines.map { engine -> async { engine to listing(engine) } }.awaitAll()
    }

  override suspend fun resolveConnection(providerId: EngineProviderId, key: EngineConnectionKey): EngineConnection? =
    connections?.firstOrNull { it.providerId == providerId && it.key == key }

  override fun findProvider(id: EngineProviderId): EngineProvider? = providers.firstOrNull { it.id == id }
}

/** An environment that fails on each call. A machine that uses it proves that its resolution does no I/O. */
internal object FailingEnvironment : ContainerDeployEnvironment {
  override suspend fun <R> listEngines(discoveryTimeout: Duration, listing: suspend (LocalEngine) -> R): List<Pair<LocalEngine, R>> =
    throw AssertionError("Unexpected read of the engines")

  override suspend fun resolveConnection(providerId: EngineProviderId, key: EngineConnectionKey): EngineConnection? =
    throw AssertionError("Unexpected resolution of the key $key")

  override fun findProvider(id: EngineProviderId): EngineProvider? = throw AssertionError("Unexpected lookup of the provider $id")
}

/** A starter that fails on each call. */
internal val failingStarter: ContainerSessionStarter = ContainerSessionStarter { _, _ -> throw AssertionError("Unexpected deployment") }

/** A starter that opens the shell of the target like the production strategy, and then gives [session]. */
internal fun shellOpeningStarter(session: () -> IjentSession): ContainerSessionStarter = ContainerSessionStarter { target, _ ->
  target.openShell()
  session()
}

/** Records each process command line. [run] gives the next output of [outputs]. [start] gives [fakeProcess]. */
internal class RecordingCliLauncher(vararg outputs: EngineCliOutput) : EngineCliLauncher {
  private val outputs = ArrayDeque(outputs.toList())

  val commandLines: MutableList<List<String>> = mutableListOf()

  override suspend fun run(accessEnvironment: EelDescriptor, executable: String, arguments: List<String>): EngineResult<EngineCliOutput> {
    commandLines += listOf(executable) + arguments
    return EngineResult.Success(outputs.removeFirst())
  }

  override suspend fun start(accessEnvironment: EelDescriptor, executable: String, arguments: List<String>): EngineResult<EelProcess> {
    commandLines += listOf(executable) + arguments
    return EngineResult.Success(fakeProcess)
  }
}
