// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.platform.containerEngine.ContainerExecRequest
import com.intellij.platform.containerEngine.ContainerOperations
import com.intellij.platform.containerEngine.ContainerRef
import com.intellij.platform.containerEngine.ContainerState
import com.intellij.platform.containerEngine.EngineConnectionId
import com.intellij.platform.containerEngine.EngineConnectionKey
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.docker.DOCKER_PROVIDER_ID
import com.intellij.platform.containerEngine.eel.ContainerEelDescriptor
import com.intellij.platform.containerEngine.eel.impl.ContainerEelUnavailableException.Reason
import com.intellij.platform.containerEngine.eel.impl.RecordingOperations.Call
import com.intellij.platform.containerEngine.podman.PODMAN_PROVIDER_ID
import com.intellij.platform.ijent.IjentSessionState
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.util.concurrent.atomic.AtomicInteger

/** The deployment of a machine with a fake [ContainerOperations]. The starter opens the shell as the production strategy does. */
class ContainerDeploymentTest {
  private val scope = CoroutineScope(Job())

  @AfterEach
  fun tearDown() {
    scope.cancel()
  }

  private val shellRequest = ContainerExecRequest(argv = listOf("/bin/sh"), user = null, workingDirectory = null, environment = emptyMap())

  private class Setup(
    val descriptor: ContainerEelDescriptor,
    val operations: RecordingOperations,
    val provider: FakeProvider,
    val environment: FakeEnvironment,
  )

  private fun setup(providerId: EngineProviderId = DOCKER_PROVIDER_ID): Setup {
    val operations = RecordingOperations(EngineResult.Success(snapshot(providerId, ContainerState.RUNNING)))
    val provider = FakeProvider(providerId) { EngineResult.Success(operations) }
    val environment = FakeEnvironment(listOf(connection(providerId)), provider)
    return Setup(ContainerEelRoots.descriptorOf(providerId, FULL_ID, CONNECTION_KEY)!!, operations, provider, environment)
  }

  private fun Setup.machine(starter: ContainerSessionStarter): ContainerEelMachine =
    ContainerEelMachines(scope, environment, starter).machine(descriptor)!!

  @Test
  fun `the deployment inspects the short ID and then starts the shell with the full ID`(): Unit = timeoutRunBlocking {
    for (providerId in listOf(DOCKER_PROVIDER_ID, PODMAN_PROVIDER_ID)) {
      val setup = setup(providerId)
      val session = FakeSession()
      val machine = setup.machine(shellOpeningStarter { session.session })

      assertSame(session.api, machine.toEelApi(setup.descriptor))

      assertEquals(
        listOf(
          Call.Inspect(ContainerRef(providerId, SHORT_ID)),
          Call.Exec(ContainerRef(providerId, FULL_ID), shellRequest),
        ),
        setup.operations.calls,
      )
      assertTrue(machine.isConnected)
      assertEquals(IjentSessionState.Deployed(session.session), machine.ijentSessionState.value)
    }
  }

  @Test
  fun `a running session is reused without engine operations`(): Unit = timeoutRunBlocking {
    val setup = setup()
    val session = FakeSession()
    val starts = AtomicInteger()
    val machine = setup.machine(shellOpeningStarter { starts.incrementAndGet(); session.session })
    machine.toEelApi(setup.descriptor)
    machine.toEelApi(setup.descriptor)
    assertEquals(1, starts.get())
    assertEquals(2, setup.operations.calls.size)
  }

  @Test
  fun `a dead session is replaced by a new session`(): Unit = timeoutRunBlocking {
    val setup = setup()
    val first = FakeSession()
    val second = FakeSession()
    val sessions = ArrayDeque(listOf(first, second))
    val machine = setup.machine(shellOpeningStarter { sessions.removeFirst().session })

    assertSame(first.api, machine.toEelApi(setup.descriptor))
    first.isRunning = false
    assertFalse(machine.isConnected)
    assertSame(second.api, machine.toEelApi(setup.descriptor))
    assertEquals(4, setup.operations.calls.size)
  }

  @Test
  fun `two concurrent calls share one deployment`(): Unit = timeoutRunBlocking {
    val setup = setup()
    val session = FakeSession()
    val started = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    val starts = AtomicInteger()
    val machine = setup.machine { target, _ ->
      starts.incrementAndGet()
      target.openShell()
      started.complete(Unit)
      release.await()
      session.session
    }

    val first = async { machine.toEelApi(setup.descriptor) }
    started.await()
    val second = async(start = CoroutineStart.UNDISPATCHED) { machine.toEelApi(setup.descriptor) }
    assertEquals(IjentSessionState.Deploying, machine.ijentSessionState.value)
    release.complete(Unit)

    assertSame(session.api, first.await())
    assertSame(session.api, second.await())
    assertEquals(1, starts.get())
    assertEquals(listOf(Call.Inspect(ContainerRef(DOCKER_PROVIDER_ID, SHORT_ID)), Call.Exec(ContainerRef(DOCKER_PROVIDER_ID, FULL_ID), shellRequest)),
                 setup.operations.calls)
  }

  @Test
  fun `a failed deployment permits a retry and the machine does not retry by itself`(): Unit = timeoutRunBlocking {
    val setup = setup()
    val connections = setup.environment.connections
    setup.environment.connections = emptyList()
    val session = FakeSession()
    val machine = setup.machine(shellOpeningStarter { session.session })

    val error = assertThrows<ContainerEelUnavailableException> { machine.toEelApi(setup.descriptor) }
    assertEquals(Reason.CONNECTION_NOT_FOUND, error.reason)
    assertEquals(IjentSessionState.Failed(error), machine.ijentSessionState.value)
    assertEquals(emptyList<Call>(), setup.operations.calls)

    setup.environment.connections = connections
    assertSame(session.api, machine.toEelApi(setup.descriptor))
    assertEquals(2, setup.operations.calls.size)
  }

  @Test
  fun `a cancelled deployment permits a retry`(): Unit = timeoutRunBlocking {
    val setup = setup()
    val session = FakeSession()
    val started = CompletableDeferred<Unit>()
    val attempts = AtomicInteger()
    val machine = setup.machine { target, _ ->
      target.openShell()
      if (attempts.incrementAndGet() == 1) {
        started.complete(Unit)
        awaitCancellation()
      }
      session.session
    }

    val cancelled = launch { machine.toEelApi(setup.descriptor) }
    started.await()
    cancelled.cancelAndJoin()
    assertEquals(IjentSessionState.NotDeployed, machine.ijentSessionState.value)

    assertSame(session.api, machine.toEelApi(setup.descriptor))
    assertEquals(2, attempts.get())
  }

  @ParameterizedTest
  @EnumSource(FailedStep::class)
  fun `each non-success result gives its failure and no exec`(step: FailedStep): Unit = timeoutRunBlocking {
    for (failure in failures) {
      val setup = setup()
      when (step) {
        FailedStep.OPERATIONS -> setup.provider.operationsResult = { failure.result }
        FailedStep.INSPECT -> setup.operations.inspectResult = failure.result
      }
      val machine = setup.machine(shellOpeningStarter { throw AssertionError("Unexpected start") })

      val error = assertThrows<ContainerEelUnavailableException> { machine.toEelApi(setup.descriptor) }
      assertEquals(failure.reason, error.reason, "$step: ${failure.result}")
      assertTrue(error.message.contains(failure.messagePart), "${error.message} has no ${failure.messagePart}")
      assertTrue(setup.operations.calls.none(Call::isExec), "$step: ${failure.result}")
    }
  }

  enum class FailedStep { OPERATIONS, INSPECT }

  private class ExpectedFailure(val result: EngineResult<Nothing>, val reason: Reason, val messagePart: String)

  private val failures = listOf(
    ExpectedFailure(EngineResult.Unsupported, Reason.UNSUPPORTED, "Test engine"),
    ExpectedFailure(EngineResult.MissingPrerequisite("The Docker engine does not run."), Reason.MISSING_PREREQUISITE, "does not run"),
    ExpectedFailure(EngineResult.MissingContainer, Reason.MISSING_CONTAINER, SHORT_ID),
    ExpectedFailure(EngineResult.Failure(1, "permission denied\n"), Reason.FAILURE, "exit code 1.\npermission denied"),
    ExpectedFailure(EngineResult.Failure(null, "the environment is gone"), Reason.FAILURE, "the environment is gone"),
  )

  @Test
  fun `a stopped container gives its failure and no exec`(): Unit = timeoutRunBlocking {
    val setup = setup()
    setup.operations.inspectResult = EngineResult.Success(snapshot(DOCKER_PROVIDER_ID, ContainerState.NOT_RUNNING))
    val error = assertThrows<ContainerEelUnavailableException> { setup.machine(failingStarter).toEelApi(setup.descriptor) }
    assertEquals(Reason.NOT_RUNNING, error.reason)
    assertEquals(listOf(Call.Inspect(ContainerRef(DOCKER_PROVIDER_ID, SHORT_ID))), setup.operations.calls)
  }

  @Test
  fun `a container whose name is the short ID of another container is not the container of the path`(): Unit = timeoutRunBlocking {
    val setup = setup()
    val otherId = "0cd1556c1c44b1f680e7d2a60448ffe94744dccb059daad89f2699ae8630bc5a"
    setup.operations.inspectResult = EngineResult.Success(snapshot(DOCKER_PROVIDER_ID, ContainerState.RUNNING, id = otherId))
    val error = assertThrows<ContainerEelUnavailableException> { setup.machine(failingStarter).toEelApi(setup.descriptor) }
    assertEquals(Reason.MISSING_CONTAINER, error.reason)
    assertEquals(1, setup.operations.calls.size)
  }

  @Test
  fun `a missing connection and a missing provider give their failures`(): Unit = timeoutRunBlocking {
    val cases = listOf<Pair<(Setup) -> Unit, Reason>>(
      { s: Setup -> s.environment.connections = listOf(connection(DOCKER_PROVIDER_ID).copy(id = EngineConnectionId("other"))) } to Reason.CONNECTION_NOT_FOUND,
      { s: Setup -> s.environment.connections = null } to Reason.CONNECTION_NOT_FOUND,
      { s: Setup -> s.environment.connections = listOf(connection(PODMAN_PROVIDER_ID)) } to Reason.CONNECTION_NOT_FOUND,
    )
    for ((change, reason) in cases) {
      val setup = setup()
      change(setup)
      val error = assertThrows<ContainerEelUnavailableException> { setup.machine(failingStarter).toEelApi(setup.descriptor) }
      assertEquals(reason, error.reason)
      assertEquals(emptyList<Call>(), setup.operations.calls)
    }

    val setup = setup()
    val withoutProvider = FakeEnvironment(setup.environment.connections)
    val machine = ContainerEelMachines(scope, withoutProvider, failingStarter).machine(setup.descriptor)!!
    assertEquals(Reason.PROVIDER_NOT_FOUND, assertThrows<ContainerEelUnavailableException> { machine.toEelApi(setup.descriptor) }.reason)
  }

  @Test
  fun `a key of an earlier version gives the outdated path failure without a call to the engine`(): Unit = timeoutRunBlocking {
    val setup = setup()
    val oldKey = EngineConnectionKey("3f2a9c1e-0b7d-4e8a-9c6f-1d2e3f4a5b6c")
    val descriptor = ContainerEelRoots.descriptorOf(DOCKER_PROVIDER_ID, FULL_ID, oldKey)!!

    val machines = ContainerEelMachines(scope, setup.environment, failingStarter)
    val error = assertThrows<ContainerEelUnavailableException> { machines.machine(descriptor)!!.toEelApi(descriptor) }

    assertEquals(Reason.OUTDATED_PATH, error.reason)
    assertEquals(emptyList<Call>(), setup.operations.calls)
  }

  @Test
  fun `a failed exec gives its failure`(): Unit = timeoutRunBlocking {
    val setup = setup()
    setup.operations.execResult = EngineResult.MissingPrerequisite("docker is not found in the test environment.")
    val error = assertThrows<ContainerEelUnavailableException> {
      setup.machine(shellOpeningStarter { throw AssertionError("Unexpected session") }).toEelApi(setup.descriptor)
    }
    assertEquals(Reason.MISSING_PREREQUISITE, error.reason)
    assertEquals(2, setup.operations.calls.size)
  }

  @Test
  fun `the session end is expected when the container does not run any more`() {
    assertTrue(isStoppedContainer(EngineResult.Success(snapshot(DOCKER_PROVIDER_ID, ContainerState.NOT_RUNNING))))
    assertTrue(isStoppedContainer(EngineResult.MissingContainer))
    assertFalse(isStoppedContainer(EngineResult.Success(snapshot(DOCKER_PROVIDER_ID, ContainerState.RUNNING))))
    assertFalse(isStoppedContainer(EngineResult.Failure(1, "")))
    assertFalse(isStoppedContainer(null))
  }

  @Test
  fun `the machine checks the descriptor`(): Unit = timeoutRunBlocking {
    val setup = setup()
    val machine = setup.machine(failingStarter)
    val other = ContainerEelRoots.descriptorOf(PODMAN_PROVIDER_ID, FULL_ID, CONNECTION_KEY)!!
    assertThrows<IllegalStateException> { machine.toEelApi(other) }
  }
}
