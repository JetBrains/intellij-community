// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.icons.AllIcons
import com.intellij.openapi.diagnostic.Attachment
import com.intellij.openapi.fileChooser.universal.UniversalFileChooserContributor.MountStatus
import com.intellij.openapi.fileChooser.universal.UniversalFileChooserContributor.Presentation
import com.intellij.openapi.fileChooser.universal.UniversalFileChooserContributor.Root
import com.intellij.platform.containerEngine.ContainerExecRequest
import com.intellij.platform.containerEngine.ContainerOperations
import com.intellij.platform.containerEngine.ContainerRef
import com.intellij.platform.containerEngine.ContainerSnapshot
import com.intellij.platform.containerEngine.ContainerState
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineConnectionId
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.docker.DOCKER_PROVIDER_ID
import com.intellij.platform.containerEngine.docker.eel.DockerEelPathFormat
import com.intellij.platform.containerEngine.docker.eel.DockerEndpointSelector
import com.intellij.platform.containerEngine.eel.ContainerEelDescriptor
import com.intellij.platform.containerEngine.podman.PODMAN_PROVIDER_ID
import com.intellij.platform.eel.EelProcess
import com.intellij.platform.eel.EelUnavailableException
import com.intellij.platform.ijent.IjentProcessExited
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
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
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The "Containers" tab with fake engine connections.
 *
 * The machines are real [ContainerEelMachine]s with a fake session starter. The list fakes fail on each operation except `list`,
 * so a test that lists the roots also proves that the listing inspects no container and starts no process.
 */
class ContainerFileChooserTabTest {
  private val scope = CoroutineScope(Job())

  @AfterEach
  fun tearDown() {
    scope.cancel()
  }

  private val dockerConnection = EngineConnection(EngineConnectionId("docker-1"), "Local Docker", DOCKER_PROVIDER_ID, FakeAccessEnvironment, emptyMap())
  private val podmanConnection = EngineConnection(EngineConnectionId("podman-1"), "Podman machine", PODMAN_PROVIDER_ID, FakeAccessEnvironment, emptyMap())

  private val dockerWeb = container(DOCKER_PROVIDER_ID, "a1b2c3d4e5f6", "web", ContainerState.RUNNING)
  private val dockerStopped = container(DOCKER_PROVIDER_ID, "0f0f0f0f0f0f", "stopped-db", ContainerState.NOT_RUNNING)
  private val podmanApi = container(PODMAN_PROVIDER_ID, "fedcba987654", "Api", ContainerState.RUNNING)
  private val podmanStopped = container(PODMAN_PROVIDER_ID, "111111111111", "old", ContainerState.NOT_RUNNING)

  private fun container(providerId: EngineProviderId, shortId: String, name: String, state: ContainerState) =
    ContainerSnapshot(ContainerRef(providerId, shortId + "0".repeat(52)), name, state, "alpine:latest")

  /** Answers only `list`. Each other operation fails the test. */
  private class ListOnlyOperations(private val list: suspend () -> EngineResult<List<ContainerSnapshot>>) : ContainerOperations {
    val listCalls = AtomicInteger()

    override suspend fun list(): EngineResult<List<ContainerSnapshot>> {
      listCalls.incrementAndGet()
      return list.invoke()
    }

    override suspend fun inspect(container: ContainerRef): EngineResult<ContainerSnapshot> = throw AssertionError("Unexpected inspect of $container")

    override suspend fun exec(container: ContainerRef, request: ContainerExecRequest): EngineResult<EelProcess> =
      throw AssertionError("Unexpected exec in $container")
  }

  /** Answers `list` with [listed] and `inspect` with the listed snapshot of the short ID. It records each `exec`. */
  private class DeployableOperations(private val listed: List<ContainerSnapshot>) : ContainerOperations {
    val execCalls = AtomicInteger()

    override suspend fun list(): EngineResult<List<ContainerSnapshot>> = EngineResult.Success(listed)

    override suspend fun inspect(container: ContainerRef): EngineResult<ContainerSnapshot> =
      listed.firstOrNull { it.ref.nativeKey.startsWith(container.nativeKey) }?.let { EngineResult.Success(it) } ?: EngineResult.MissingContainer

    override suspend fun exec(container: ContainerRef, request: ContainerExecRequest): EngineResult<EelProcess> {
      execCalls.incrementAndGet()
      return EngineResult.Success(fakeProcess)
    }
  }

  /** The sessions of real machines of [ContainerEelMachines]. */
  private class MachineSessions(private val machines: ContainerEelMachines) : ContainerChooserSessions {
    override fun isConnected(descriptor: ContainerEelDescriptor): Boolean = machines.machine(descriptor)!!.isConnected

    override suspend fun connect(descriptor: ContainerEelDescriptor) {
      machines.machine(descriptor)!!.toEelApi(descriptor)
    }
  }

  private fun tab(
    environment: ContainerDeployEnvironment,
    starter: ContainerSessionStarter = failingStarter,
    timeout: Duration = 5.seconds,
    progress: ContainerProgress = ContainerProgress { _, task -> task(); true },
  ): ContainerFileChooserTab =
    ContainerFileChooserTab(environment, MachineSessions(ContainerEelMachines(scope, environment, starter)), timeout, progress)

  private fun twoConnections(): FakeEnvironment = FakeEnvironment(
    listOf(dockerConnection, podmanConnection),
    FakeProvider(DOCKER_PROVIDER_ID) { EngineResult.Success(ListOnlyOperations { EngineResult.Success(listOf(dockerWeb, dockerStopped)) }) },
    FakeProvider(PODMAN_PROVIDER_ID) { EngineResult.Success(ListOnlyOperations { EngineResult.Success(listOf(podmanStopped, podmanApi)) }) },
  )

  private fun rootPathOf(connection: EngineConnection, snapshot: ContainerSnapshot): String =
    ContainerEelRoots.descriptorOf(connection.providerId, snapshot.ref.nativeKey, connection.key)!!.rootPathString

  @Test
  fun `the roots are the running and the stopped containers of all connections`(): Unit = timeoutRunBlocking {
    val tab = tab(twoConnections())

    val roots = tab.getRoots()

    // The running and the stopped containers go in one order, by the name.
    assertEquals(listOf("Api", "old", "stopped-db", "web"), roots.map { it.presentation.presentableName })
    assertEquals(listOf("Podman machine", "Stopped", "Stopped", "Local Docker"), roots.map { it.presentation.comment })
    assertEquals(
      listOf(
        rootPathOf(podmanConnection, podmanApi), rootPathOf(podmanConnection, podmanStopped),
        rootPathOf(dockerConnection, dockerStopped), rootPathOf(dockerConnection, dockerWeb),
      ),
      roots.map { it.id },
    )
    assertEquals("/\$podman.ij/fedcba987654@c~local-podman-1", roots[0].id.replace("//podman.ij/", "/\$podman.ij/"))
    assertTrue(roots.all { it.presentation.icon === AllIcons.FileTypes.Docker })
    // No session exists, so each root is virtual. The fakes prove that no inspect and no exec ran, and the starter that no deployment ran.
    assertTrue(roots.all { it.path == null }, "$roots")

    // The ID is stable: the next listing gives the same roots.
    assertEquals(roots, tab.getRoots())

    val podmanInfo = ContainerRootInfo(PODMAN_PROVIDER_ID, podmanConnection.key, "Podman machine", "alpine:latest", null)
    val dockerInfo = ContainerRootInfo(DOCKER_PROVIDER_ID, dockerConnection.key, "Local Docker", "alpine:latest", null)
    assertEquals(podmanInfo, tab.rootInfoOf(roots[0].id))
    assertEquals(dockerInfo, tab.rootInfoOf(roots[3].id))
    assertNull(tab.rootInfoOf(rootPathOf(dockerConnection, dockerStopped)))
  }

  @Test
  fun `a failing and a hanging connection do not block the other connections`(): Unit = timeoutRunBlocking {
    val failing = EngineConnection(EngineConnectionId("failing"), "Failing", DOCKER_PROVIDER_ID, FakeAccessEnvironment, emptyMap())
    val throwing = EngineConnection(EngineConnectionId("throwing"), "Throwing", DOCKER_PROVIDER_ID, FakeAccessEnvironment, emptyMap())
    val hanging = EngineConnection(EngineConnectionId("hanging"), "Hanging", DOCKER_PROVIDER_ID, FakeAccessEnvironment, emptyMap())
    val noProvider = EngineConnection(EngineConnectionId("other"), "Other", EngineProviderId("other"), FakeAccessEnvironment, emptyMap())
    val docker = FakeProvider(DOCKER_PROVIDER_ID) { connection ->
      when (connection.id) {
        failing.id -> EngineResult.Success(ListOnlyOperations { EngineResult.Failure(1, "Cannot connect to the Docker daemon") })
        throwing.id -> throw IllegalStateException("A broken connector")
        hanging.id -> EngineResult.Success(ListOnlyOperations { awaitCancellation() })
        else -> EngineResult.Success(ListOnlyOperations { EngineResult.Success(listOf(dockerWeb)) })
      }
    }
    val environment = FakeEnvironment(listOf(failing, hanging, throwing, noProvider, dockerConnection), docker)
    val tab = tab(environment, timeout = 200.milliseconds)

    val roots = tab.getRoots()

    assertEquals(listOf(rootPathOf(dockerConnection, dockerWeb)), roots.map { it.id })
  }

  @Test
  fun `the tab owns only the paths of this module`() {
    val tab = tab(FailingEnvironment)
    val docker = ContainerEelRoots.descriptorOf(DOCKER_PROVIDER_ID, FULL_ID, CONNECTION_KEY)!!.rootPathString
    val podman = ContainerEelRoots.descriptorOf(PODMAN_PROVIDER_ID, FULL_ID, CONNECTION_KEY)!!.rootPathString
    val id = DockerEelPathFormat.ContainerIdentifier.Id(SHORT_ID)
    val endpoint = DockerEelPathFormat.Standard().buildRootPath(id, DockerEndpointSelector.Endpoint("tcp://192.168.1.10:2375")).toString()
    val default = DockerEelPathFormat.Standard().buildRootPath(id, DockerEndpointSelector.Default).toString()
    val devcontainer = DockerEelPathFormat.Devcontainer()
      .buildRootPath(DockerEelPathFormat.ContainerIdentifier.DevcontainerId(SHORT_ID), DockerEndpointSelector.Connection(CONNECTION_KEY))
      .toString()

    assertTrue(tab.ownsPath(Path.of(docker)))
    assertTrue(tab.ownsPath(Path.of(docker, "etc", "os-release")))
    assertTrue(tab.ownsPath(Path.of(podman, "tmp")))
    assertFalse(tab.ownsPath(Path.of(endpoint, "etc")), endpoint)
    assertFalse(tab.ownsPath(Path.of(default, "etc")), default)
    assertFalse(tab.ownsPath(Path.of(devcontainer, "workspace")), devcontainer)
    assertFalse(tab.ownsPath(Path.of(System.getProperty("user.home"))))
    assertFalse(tab.ownsPath(Path.of("relative")))
  }

  @Test
  fun `a mount of a virtual root deploys once and makes the root real`(): Unit = timeoutRunBlocking {
    val operations = DeployableOperations(listOf(dockerWeb))
    val environment = FakeEnvironment(listOf(dockerConnection), FakeProvider(DOCKER_PROVIDER_ID) { EngineResult.Success(operations) })
    val starts = AtomicInteger()
    val session = FakeSession()
    val tab = tab(environment, shellOpeningStarter { starts.incrementAndGet(); session.session })

    val virtual = tab.getRoots().single()
    assertNull(virtual.path)
    assertEquals(0, starts.get())

    val mounted = tab.mountVirtualRoot(virtual)

    assertEquals(Path.of(virtual.id), mounted)
    assertEquals(1, starts.get())
    assertEquals(1, operations.execCalls.get())
    val real = tab.getRoots().single()
    assertEquals(virtual.id, real.id)
    assertEquals(mounted, real.path)
    assertEquals("Local Docker", real.presentation.comment)
    assertEquals(MountStatus.Mounted, tab.getMountStatus(real.path!!))

    // A second mount reuses the session.
    tab.mount(real.path!!)
    assertEquals(1, starts.get())

    session.isRunning = false
    assertEquals(MountStatus.Unmounted, tab.getMountStatus(real.path!!))
    assertNull(tab.getRoots().single().path)
  }

  @Test
  fun `a failed mount shows the localized reason on each next listing`(): Unit = timeoutRunBlocking {
    // The list shows a running container, and then the container stops before the deployment inspects it.
    val stopped = dockerWeb.copy(state = ContainerState.NOT_RUNNING)
    val operations = object : ContainerOperations {
      override suspend fun list(): EngineResult<List<ContainerSnapshot>> = EngineResult.Success(listOf(dockerWeb))
      override suspend fun inspect(container: ContainerRef): EngineResult<ContainerSnapshot> = EngineResult.Success(stopped)
      override suspend fun exec(container: ContainerRef, request: ContainerExecRequest): EngineResult<EelProcess> =
        throw AssertionError("Unexpected exec")
    }
    val environment = FakeEnvironment(listOf(dockerConnection), FakeProvider(DOCKER_PROVIDER_ID) { EngineResult.Success(operations) })
    val tab = tab(environment, shellOpeningStarter { throw AssertionError("Unexpected start") })
    val expected = ContainerEngineEelBundle.message("container.not.running", "web", "Local Docker")

    val virtual = tab.getRoots().single()
    assertNull(tab.mountVirtualRoot(virtual))

    // The failure stays on each next listing, so a periodic listing does not remove it.
    repeat(2) {
      val failed = tab.getRoots().single()
      assertNull(failed.path)
      assertEquals("Container not running", failed.presentation.comment)
      assertSame(AllIcons.General.Error, failed.presentation.icon)
    }
    assertEquals(ContainerFailure("Container not running", expected), tab.rootInfoOf(virtual.id)!!.failure)

    // A mount of a real root throws, and the chooser shows the message of the exception on the root.
    val error = assertThrows<ContainerEelUnavailableException> { tab.mount(Path.of(virtual.id)) }
    assertEquals(ContainerEelUnavailableException.Reason.NOT_RUNNING, error.reason)
    assertEquals(expected, error.localizedMessage)

    // The mount attempt removed the old failure.
    assertNull(tab.rootInfoOf(virtual.id)!!.failure)
    assertEquals("Local Docker", tab.getRoots().single().presentation.comment)
  }

  @Test
  fun `an exit of the deployment shell gives the short cause as the comment and the stderr in the details`(): Unit = timeoutRunBlocking {
    val operations = DeployableOperations(listOf(dockerWeb))
    val environment = FakeEnvironment(listOf(dockerConnection), FakeProvider(DOCKER_PROVIDER_ID) { EngineResult.Success(operations) })
    val stderr = "mktemp: failed to create directory via template '/tmp/tmp.XXXXXXXXXX': Read-only file system"
    val tab = tab(environment, shellOpeningStarter {
      val exit = IjentProcessExited(
        "The process Container docker:a1b2c3d4e5f6@${dockerConnection.id.value} suddenly exited with the code 1",
        null,
        Attachment("stderr", "$stderr\n"),
      )
      throw exit.copyForCaller()
    })
    val headline = ContainerEngineEelBundle.message("container.agent.read.only.file.system")

    val virtual = tab.getRoots().single()
    assertNull(tab.mountVirtualRoot(virtual))

    val failed = tab.getRoots().single()
    assertEquals("Read-only file system", failed.presentation.comment)
    assertSame(AllIcons.General.Error, failed.presentation.icon)
    assertEquals(ContainerFailure("Read-only file system", headline, listOf(stderr)), tab.rootInfoOf(virtual.id)!!.failure)
  }

  /** Sessions whose [connect] throws [error] when it is not null, and else connects. */
  private class ScriptedSessions(@Volatile var error: EelUnavailableException?) : ContainerChooserSessions {
    constructor(failure: String) : this(ContainerEelUnavailableException(ContainerEelUnavailableException.Reason.FAILURE, failure, null))

    @Volatile
    var connected = false

    override fun isConnected(descriptor: ContainerEelDescriptor): Boolean = connected

    override suspend fun connect(descriptor: ContainerEelDescriptor) {
      error?.let { throw it }
      connected = true
    }
  }

  private fun scriptedTab(environment: ContainerDeployEnvironment, sessions: ContainerChooserSessions): ContainerFileChooserTab =
    ContainerFileChooserTab(environment, sessions, 5.seconds, ContainerProgress { _, task -> task(); true })

  private val longFailure =
    "\n   The IJent binary is not compatible with the container web: ${"the architecture differs ".repeat(6)}\n" +
    "Expected: linux-x86_64\nActual: linux-aarch64\nSee the log for details."

  @Test
  fun `a long failure gives a short comment, keeps the full failure and goes at the next mount`(): Unit = timeoutRunBlocking {
    val environment = FakeEnvironment(
      listOf(dockerConnection),
      FakeProvider(DOCKER_PROVIDER_ID) { EngineResult.Success(ListOnlyOperations { EngineResult.Success(listOf(dockerWeb)) }) },
    )
    val sessions = ScriptedSessions(longFailure)
    val tab = scriptedTab(environment, sessions)

    val virtual = tab.getRoots().single()
    assertNull(tab.mountVirtualRoot(virtual))

    repeat(2) {
      assertEquals("Engine failed", tab.getRoots().single().presentation.comment)
    }
    assertEquals(ContainerFailure("Engine failed", longFailure), tab.rootInfoOf(virtual.id)!!.failure)

    sessions.error = null
    assertEquals(Path.of(virtual.id), tab.mountVirtualRoot(virtual))

    assertNull(tab.rootInfoOf(virtual.id)!!.failure)
    val real = tab.getRoots().single()
    assertEquals("Local Docker", real.presentation.comment)
    assertSame(AllIcons.FileTypes.Docker, real.presentation.icon)
  }

  @Test
  fun `a failure goes when the container is no longer listed`(): Unit = timeoutRunBlocking {
    var listed = listOf(dockerWeb)
    val environment = FakeEnvironment(
      listOf(dockerConnection),
      FakeProvider(DOCKER_PROVIDER_ID) { EngineResult.Success(ListOnlyOperations { EngineResult.Success(listed) }) },
    )
    val tab = scriptedTab(environment, ScriptedSessions("The deployment failed"))

    val virtual = tab.getRoots().single()
    assertNull(tab.mountVirtualRoot(virtual))
    assertEquals("Engine failed", tab.getRoots().single().presentation.comment)

    listed = emptyList()
    assertEquals(emptyList<Root>(), tab.getRoots())
    assertNull(tab.rootInfoOf(virtual.id))

    listed = listOf(dockerWeb)
    assertEquals("Local Docker", tab.getRoots().single().presentation.comment)
  }

  @Test
  fun `a failure of another kind gives a generic short cause and keeps the message`(): Unit = timeoutRunBlocking {
    val environment = FakeEnvironment(
      listOf(dockerConnection),
      FakeProvider(DOCKER_PROVIDER_ID) { EngineResult.Success(ListOnlyOperations { EngineResult.Success(listOf(dockerWeb)) }) },
    )
    val tab = scriptedTab(environment, ScriptedSessions(EelUnavailableException.CommunicationFailure("The connection is lost", null)))

    val virtual = tab.getRoots().single()
    assertNull(tab.mountVirtualRoot(virtual))

    assertEquals("Cannot connect", tab.getRoots().single().presentation.comment)
    assertEquals(ContainerFailure("Cannot connect", "The connection is lost"), tab.rootInfoOf(virtual.id)!!.failure)
  }

  @Test
  fun `a cancelled mount leaves no failure and a later mount deploys again`(): Unit = timeoutRunBlocking {
    val operations = DeployableOperations(listOf(dockerWeb))
    val environment = FakeEnvironment(listOf(dockerConnection), FakeProvider(DOCKER_PROVIDER_ID) { EngineResult.Success(operations) })
    val session = FakeSession()
    val starts = AtomicInteger()
    val cancelledDeployments = AtomicInteger()
    val deploying = Channel<Unit>(Channel.UNLIMITED)
    // The first two deployments wait until the cancel of the user. The third one gives a session.
    val starter = ContainerSessionStarter { target, _ ->
      target.openShell()
      if (starts.incrementAndGet() > 2) return@ContainerSessionStarter session.session
      deploying.send(Unit)
      try {
        awaitCancellation()
      }
      finally {
        cancelledDeployments.incrementAndGet()
      }
    }
    // The user cancels the progress of the first two deployments when they run, and waits for the end of the third one.
    val titles = mutableListOf<String>()
    val progress = DelayedContainerProgress(Duration.ZERO, title = { "Connecting to $it" }) { title, awaitTask ->
      titles += title
      if (titles.size > 2) awaitTask() else deploying.receive()
    }
    val tab = tab(environment, starter, progress = progress)

    val virtual = tab.getRoots().single()
    assertNull(tab.mountVirtualRoot(virtual))

    assertEquals(1, cancelledDeployments.get())
    assertEquals(listOf("Connecting to web"), titles)
    val afterCancel = tab.getRoots().single()
    assertNull(afterCancel.path)
    assertEquals("Local Docker", afterCancel.presentation.comment)
    assertSame(AllIcons.FileTypes.Docker, afterCancel.presentation.icon)

    // A cancelled mount of a real root also leaves a virtual root and no failure.
    tab.mount(Path.of(virtual.id))
    assertEquals(2, cancelledDeployments.get())
    assertEquals(listOf("Connecting to web", "Connecting to web"), titles)
    assertNull(tab.getRoots().single().path)

    val mounted = tab.mountVirtualRoot(virtual)

    assertEquals(Path.of(virtual.id), mounted)
    assertEquals(3, starts.get())
    assertEquals(mounted, tab.getRoots().single().path)
  }

  @Test
  fun `a root that the module does not serve mounts nothing`(): Unit = timeoutRunBlocking {
    val tab = tab(FailingEnvironment)
    assertNull(tab.mountVirtualRoot(Root("/home/user", Presentation("user"))))
    tab.mount(Path.of("/home/user"))
    assertEquals(MountStatus.Unmounted, tab.getMountStatus(Path.of("/home/user")))
  }

  @Test
  fun `the no-entries text depends on the effective connections of the last listing`(): Unit = timeoutRunBlocking {
    val noService = tab(FakeEnvironment(null))
    val noConnections = tab(FakeEnvironment(emptyList()))
    val withConnections = tab(FakeEnvironment(listOf(dockerConnection), FakeProvider(DOCKER_PROVIDER_ID) { EngineResult.Unsupported }))
    noService.getRoots()
    noConnections.getRoots()
    withConnections.getRoots()

    val addConnection = ContainerEngineEelBundle.message("file.chooser.no.connections")
    assertEquals(addConnection, noService.getNoEntriesText())
    assertEquals(addConnection, noConnections.getNoEntriesText())
    assertTrue(addConnection.contains("Container Engines"), addConnection)
    assertEquals("The IDE found no container engine. Add a connection in the Container Engines settings.", addConnection)
    assertEquals(ContainerEngineEelBundle.message("file.chooser.engines.unavailable"), withConnections.getNoEntriesText())
    assertEquals("Containers", noService.tabTitle)
  }

  @Test
  fun `the no-entries text follows the last listing`(): Unit = timeoutRunBlocking {
    val environment = FakeEnvironment(
      emptyList(),
      FakeProvider(DOCKER_PROVIDER_ID) { EngineResult.Success(ListOnlyOperations { EngineResult.Success(emptyList()) }) },
    )
    val tab = tab(environment)
    tab.getRoots()
    assertEquals(ContainerEngineEelBundle.message("file.chooser.no.connections"), tab.getNoEntriesText())

    environment.connections = listOf(dockerConnection)
    tab.getRoots()
    assertEquals(ContainerEngineEelBundle.message("file.chooser.no.containers"), tab.getNoEntriesText())
  }

  @Test
  fun `the filtered roots are the root of the container of the path`(): Unit = timeoutRunBlocking {
    val listed = listOf(dockerWeb, dockerStopped)
    val environment = FakeEnvironment(
      listOf(dockerConnection),
      FakeProvider(DOCKER_PROVIDER_ID) { EngineResult.Success(DeployableOperations(listed)) },
    )
    val tab = tab(environment)
    val webRoot = rootPathOf(dockerConnection, dockerWeb)

    val roots = tab.getFilteredRoots(Path.of(webRoot, "workspace"))

    assertEquals(listOf(webRoot), roots.map { it.id })
    assertEquals(listOf("web"), roots.map { it.presentation.presentableName })
    assertEquals(emptyList<Root>(), tab.getFilteredRoots(Path.of("/home/user")))
    // A stopped container gives a virtual root, and a mount starts it.
    val stoppedRoot = tab.getFilteredRoots(Path.of(rootPathOf(dockerConnection, dockerStopped))).single()
    assertEquals("Stopped", stoppedRoot.presentation.comment)
    assertEquals(listOf(rootPathOf(dockerConnection, dockerStopped)), tab.stoppedContainers().map { it.rootId })
  }

  @Test
  fun `the filtered roots of a path that the engine cannot resolve are empty`(): Unit = timeoutRunBlocking {
    val environment = FakeEnvironment(
      listOf(dockerConnection),
      FakeProvider(DOCKER_PROVIDER_ID) { EngineResult.Success(DeployableOperations(emptyList())) },
    )

    val tab = tab(environment)
    assertEquals(emptyList<Root>(), tab.getFilteredRoots(Path.of(rootPathOf(dockerConnection, dockerWeb))))
    // A connection exists, and no container exists.
    tab.getRoots()
    assertEquals(ContainerEngineEelBundle.message("file.chooser.no.containers"), tab.getNoEntriesText())
  }

  @Test
  fun `the filtered roots keep a container in one set only`(): Unit = timeoutRunBlocking {
    val operations = StateOperations(listOf(dockerWeb))
    val tab = tab(stateEnvironment(operations))
    val id = rootPathOf(dockerConnection, dockerWeb)
    assertEquals(listOf(id), tab.getRoots().map { it.id })
    assertNotNull(tab.rootInfoOf(id))

    // The container stops after the listing.
    operations.listed = listOf(dockerWeb.copy(state = ContainerState.NOT_RUNNING))
    assertEquals("Stopped", tab.getFilteredRoots(Path.of(id)).single().presentation.comment)
    assertNull(tab.rootInfoOf(id))
    assertEquals(listOf(id), tab.stoppedContainers().map { it.rootId })

    // The container runs again.
    operations.listed = listOf(dockerWeb)
    assertEquals("Local Docker", tab.getFilteredRoots(Path.of(id)).single().presentation.comment)
    assertNotNull(tab.rootInfoOf(id))
    assertEquals(emptyList<ContainerStoppedInfo>(), tab.stoppedContainers())
  }

  @Test
  fun `the filtered roots give an empty list when the inspect does not end in the time limit`(): Unit = timeoutRunBlocking {
    val operations = object : ContainerOperations {
      override suspend fun list(): EngineResult<List<ContainerSnapshot>> = EngineResult.Success(emptyList())
      override suspend fun inspect(container: ContainerRef): EngineResult<ContainerSnapshot> = awaitCancellation()
      override suspend fun exec(container: ContainerRef, request: ContainerExecRequest): EngineResult<EelProcess> =
        throw AssertionError("Unexpected exec")
    }
    val tab = tab(stateEnvironment(operations), timeout = 200.milliseconds)

    assertEquals(emptyList<Root>(), tab.getFilteredRoots(Path.of(rootPathOf(dockerConnection, dockerWeb))))
  }

  @Test
  fun `the statuses give the numbers of running and stopped containers and the reason of each failed listing`(): Unit = timeoutRunBlocking {
    val empty = EngineConnection(EngineConnectionId("empty"), "Empty", DOCKER_PROVIDER_ID, FakeAccessEnvironment, emptyMap())
    val failing = EngineConnection(EngineConnectionId("failing"), "Failing", DOCKER_PROVIDER_ID, FakeAccessEnvironment, emptyMap())
    val hanging = EngineConnection(EngineConnectionId("hanging"), "Hanging", DOCKER_PROVIDER_ID, FakeAccessEnvironment, emptyMap())
    val noProvider = EngineConnection(EngineConnectionId("other"), "Other", EngineProviderId("other"), FakeAccessEnvironment, emptyMap())
    val docker = FakeProvider(DOCKER_PROVIDER_ID) { connection ->
      when (connection.id) {
        empty.id -> EngineResult.Success(ListOnlyOperations { EngineResult.Success(listOf(dockerStopped)) })
        failing.id -> EngineResult.Success(ListOnlyOperations { EngineResult.Failure(1, "Cannot connect to the Docker daemon") })
        hanging.id -> EngineResult.Success(ListOnlyOperations { awaitCancellation() })
        else -> EngineResult.Success(ListOnlyOperations { EngineResult.Success(listOf(dockerWeb, dockerStopped)) })
      }
    }
    val environment = FakeEnvironment(listOf(dockerConnection, empty, failing, hanging, noProvider), docker)
    val tab = tab(environment, timeout = 200.milliseconds)
    assertEquals(emptyList<ContainerConnectionStatus>(), tab.connectionStatuses())

    tab.getRoots()

    assertEquals(
      listOf(
        ContainerConnectionStatus(DOCKER_PROVIDER_ID, dockerConnection.key, "Local Docker", 1, null, stoppedContainers = 1),
        ContainerConnectionStatus(DOCKER_PROVIDER_ID, empty.key, "Empty", 0, null, stoppedContainers = 1),
        ContainerConnectionStatus(
          DOCKER_PROVIDER_ID, failing.key, "Failing", 0,
          ContainerFailure(
            "Engine failed",
            ContainerEngineEelBundle.message("container.engine.failed", "Failing", "1"),
            listOf("Cannot connect to the Docker daemon"),
          ),
        ),
        ContainerConnectionStatus(
          DOCKER_PROVIDER_ID, hanging.key, "Hanging", 0,
          ContainerFailure("Engine did not answer", ContainerEngineEelBundle.message("container.list.timeout", "1")),
        ),
        ContainerConnectionStatus(
          EngineProviderId("other"), noProvider.key, "Other", 0,
          ContainerFailure("Container engine not available", ContainerEngineEelBundle.message("container.provider.not.found", "other")),
        ),
      ),
      tab.connectionStatuses(),
    )
    assertEquals("The engine did not answer in 1 seconds.", ContainerEngineEelBundle.message("container.list.timeout", "1"))
    // Some connections answered, so the text tells that no container exists.
    assertEquals(ContainerEngineEelBundle.message("file.chooser.no.containers"), tab.getNoEntriesText())
  }

  @Test
  fun `the statuses follow the last listing`(): Unit = timeoutRunBlocking {
    var result: EngineResult<List<ContainerSnapshot>> = EngineResult.MissingPrerequisite("Start the Podman machine.")
    val environment = FakeEnvironment(
      listOf(podmanConnection),
      FakeProvider(PODMAN_PROVIDER_ID) { EngineResult.Success(ListOnlyOperations { result }) },
    )
    val tab = tab(environment)

    tab.getRoots()
    assertEquals(
      listOf(
        ContainerConnectionStatus(
          PODMAN_PROVIDER_ID, podmanConnection.key, "Podman machine", 0,
          ContainerFailure("Missing prerequisite", "Start the Podman machine."),
        ),
      ),
      tab.connectionStatuses(),
    )

    result = EngineResult.Success(listOf(podmanApi, podmanStopped))
    tab.getRoots()
    val status = ContainerConnectionStatus(PODMAN_PROVIDER_ID, podmanConnection.key, "Podman machine", 1, null, stoppedContainers = 1)
    assertEquals(listOf(status), tab.connectionStatuses())
  }

  @Test
  fun `the no-entries text tells that no engine answered when each connection failed`(): Unit = timeoutRunBlocking {
    val environment = FakeEnvironment(
      listOf(dockerConnection, podmanConnection),
      FakeProvider(DOCKER_PROVIDER_ID) { EngineResult.Success(ListOnlyOperations { EngineResult.Unsupported }) },
      FakeProvider(PODMAN_PROVIDER_ID) { throw IllegalStateException("A broken connector") },
    )
    val tab = tab(environment)

    assertEquals(emptyList<Root>(), tab.getRoots())

    assertEquals(
      listOf(
        ContainerFailure("Not supported by the engine", ContainerEngineEelBundle.message("container.list.unsupported")),
        ContainerFailure("Engine failed", ContainerEngineEelBundle.message("container.list.failed"), listOf("A broken connector")),
      ),
      tab.connectionStatuses().map { it.failure },
    )
    assertEquals(ContainerEngineEelBundle.message("file.chooser.engines.unavailable"), tab.getNoEntriesText())
    assertEquals("The IDE cannot list the containers of the engine connections.", tab.getNoEntriesText())
  }

  // region The stopped containers and the start and stop operations

  /** Answers `list` with [listed], `inspect` with the listed snapshot of the short ID, and records each `start` and `stop`. */
  private class StateOperations(@Volatile var listed: List<ContainerSnapshot>) : ContainerOperations {
    val calls: MutableList<String> = mutableListOf()

    @Volatile
    var startResult: suspend () -> EngineResult<Unit> = { EngineResult.Success(Unit) }

    @Volatile
    var stopResult: suspend () -> EngineResult<Unit> = { EngineResult.Success(Unit) }

    override suspend fun list(): EngineResult<List<ContainerSnapshot>> = EngineResult.Success(listed)

    override suspend fun inspect(container: ContainerRef): EngineResult<ContainerSnapshot> =
      listed.firstOrNull { it.ref.nativeKey.startsWith(container.nativeKey) }?.let { EngineResult.Success(it) } ?: EngineResult.MissingContainer

    override suspend fun exec(container: ContainerRef, request: ContainerExecRequest): EngineResult<EelProcess> =
      EngineResult.Success(fakeProcess)

    override suspend fun start(container: ContainerRef): EngineResult<Unit> {
      synchronized(calls) { calls += "start ${container.nativeKey}" }
      return startResult()
    }

    override suspend fun stop(container: ContainerRef): EngineResult<Unit> {
      synchronized(calls) { calls += "stop ${container.nativeKey}" }
      return stopResult()
    }
  }

  private fun stateEnvironment(operations: ContainerOperations): FakeEnvironment =
    FakeEnvironment(listOf(dockerConnection), FakeProvider(DOCKER_PROVIDER_ID) { EngineResult.Success(operations) })

  @Test
  fun `the stopped containers are virtual roots with the comment Stopped and the root ID of a running container`(): Unit = timeoutRunBlocking {
    val tab = tab(twoConnections())
    assertEquals(emptyList<ContainerStoppedInfo>(), tab.stoppedContainers())

    val roots = tab.getRoots()

    assertEquals(
      listOf(
        ContainerStoppedInfo(
          rootPathOf(podmanConnection, podmanStopped), "old", "alpine:latest", PODMAN_PROVIDER_ID, podmanConnection.key, "Podman machine",
        ),
        ContainerStoppedInfo(
          rootPathOf(dockerConnection, dockerStopped), "stopped-db", "alpine:latest",
          DOCKER_PROVIDER_ID, dockerConnection.key, "Local Docker",
        ),
      ),
      tab.stoppedContainers(),
    )
    val stoppedIds = tab.stoppedContainers().map { it.rootId }
    val stoppedRoots = roots.filter { it.id in stoppedIds }
    assertEquals(stoppedIds.toSet(), stoppedRoots.map { it.id }.toSet())
    assertTrue(stoppedRoots.all { it.path == null && it.presentation.comment == "Stopped" }, "$stoppedRoots")
    assertTrue(stoppedRoots.all { it.presentation.icon === AllIcons.FileTypes.Docker }, "$stoppedRoots")
    assertEquals(ContainerEngineEelBundle.message("file.chooser.root.stopped"), stoppedRoots[0].presentation.comment)
    assertTrue(stoppedIds.all { tab.rootInfoOf(it) == null })
    assertEquals("/\$podman.ij/111111111111@c~local-podman-1", stoppedIds[0].replace("//podman.ij/", "/\$podman.ij/"))
  }

  @Test
  fun `a container keeps its ID when it starts and when it stops`(): Unit = timeoutRunBlocking {
    val operations = StateOperations(listOf(dockerStopped))
    val tab = tab(stateEnvironment(operations))

    val roots = tab.getRoots()
    val stoppedId = tab.stoppedContainers().single().rootId
    assertEquals(listOf(stoppedId), roots.map { it.id })

    operations.listed = listOf(dockerStopped.copy(state = ContainerState.RUNNING))
    assertEquals(listOf(stoppedId), tab.getRoots().map { it.id })
    assertEquals(emptyList<ContainerStoppedInfo>(), tab.stoppedContainers())

    operations.listed = listOf(dockerStopped)
    assertEquals(listOf(stoppedId), tab.getRoots().map { it.id })
    assertEquals(listOf(stoppedId), tab.stoppedContainers().map { it.rootId })
    val status = ContainerConnectionStatus(DOCKER_PROVIDER_ID, dockerConnection.key, "Local Docker", 0, null, stoppedContainers = 1)
    assertEquals(listOf(status), tab.connectionStatuses())
  }

  @Test
  fun `start and stop inspect the container and use its full ID`(): Unit = timeoutRunBlocking {
    val operations = StateOperations(listOf(dockerWeb, dockerStopped))
    val tab = tab(stateEnvironment(operations))
    tab.getRoots()
    val stoppedId = tab.stoppedContainers().single().rootId
    val webId = rootPathOf(dockerConnection, dockerWeb)

    assertNull(tab.startContainer(stoppedId))
    assertNull(tab.stopContainer(webId))
    // A start of a running container goes to the engine, which answers with a success.
    assertNull(tab.startContainer(webId))

    assertEquals(
      listOf("start ${dockerStopped.ref.nativeKey}", "stop ${dockerWeb.ref.nativeKey}", "start ${dockerWeb.ref.nativeKey}"),
      operations.calls,
    )
    // The operations do not change the last listing.
    assertEquals(listOf(stoppedId), tab.stoppedContainers().map { it.rootId })
  }

  @Test
  fun `a failed start or stop gives the change and the cause of the engine`(): Unit = timeoutRunBlocking {
    val operations = StateOperations(listOf(dockerWeb, dockerStopped))
    val tab = tab(stateEnvironment(operations))
    tab.getRoots()
    val stoppedId = tab.stoppedContainers().single().rootId
    val webId = rootPathOf(dockerConnection, dockerWeb)

    operations.startResult = { EngineResult.Failure(1, "Error response from daemon: cannot start\n") }
    assertEquals(
      ContainerFailure(
        "Cannot start",
        "The IDE cannot start the container stopped-db. " + ContainerEngineEelBundle.message("container.engine.failed", "Local Docker", "1"),
        listOf("Error response from daemon: cannot start"),
      ),
      tab.startContainer(stoppedId),
    )

    operations.stopResult = { EngineResult.MissingContainer }
    val notFound = ContainerEngineEelBundle.message("container.not.found", dockerWeb.ref.nativeKey.take(12), "Local Docker")
    assertEquals(ContainerFailure("Cannot stop", "The IDE cannot stop the container web. $notFound"), tab.stopContainer(webId))

    operations.stopResult = { EngineResult.MissingPrerequisite("Start the engine.") }
    assertEquals(ContainerFailure("Cannot stop", "The IDE cannot stop the container web. Start the engine."), tab.stopContainer(webId))

    operations.startResult = { EngineResult.Unsupported }
    val unsupported = ContainerEngineEelBundle.message("container.state.change.unsupported", "Local Docker")
    assertEquals(ContainerFailure("Cannot start", "The IDE cannot start the container web. $unsupported"), tab.startContainer(webId))
  }

  @Test
  fun `an engine without the start and stop operations gives a failure`(): Unit = timeoutRunBlocking {
    val tab = tab(stateEnvironment(DeployableOperations(listOf(dockerStopped))))
    tab.getRoots()
    val stoppedId = tab.stoppedContainers().single().rootId
    val unsupported = ContainerEngineEelBundle.message("container.state.change.unsupported", "Local Docker")

    assertEquals(ContainerFailure("Cannot start", "The IDE cannot start the container stopped-db. $unsupported"), tab.startContainer(stoppedId))
    assertEquals(ContainerFailure("Cannot stop", "The IDE cannot stop the container stopped-db. $unsupported"), tab.stopContainer(stoppedId))
  }

  @Test
  fun `a failed resolution of the container gives a failure and runs no change`(): Unit = timeoutRunBlocking {
    val operations = StateOperations(listOf(dockerStopped))
    val environment = stateEnvironment(operations)
    val tab = tab(environment)
    tab.getRoots()
    val stoppedId = tab.stoppedContainers().single().rootId

    // Somebody removed the container after the listing.
    operations.listed = emptyList()
    val notFound = ContainerEngineEelBundle.message("container.not.found", "0f0f0f0f0f0f", "Local Docker")
    assertEquals(ContainerFailure("Cannot start", "The IDE cannot start the container stopped-db. $notFound"), tab.startContainer(stoppedId))

    // Somebody removed the connection.
    environment.connections = emptyList()
    val noConnection = ContainerEngineEelBundle.message("container.connection.not.found", "Fake docker")
    assertEquals(ContainerFailure("Cannot stop", "The IDE cannot stop the container stopped-db. $noConnection"), tab.stopContainer(stoppedId))
    assertEquals(emptyList<String>(), operations.calls)

    // A root that the module does not serve.
    assertEquals(ContainerFailure("Cannot start", "The IDE cannot start the container /home/user."), tab.startContainer("/home/user"))
  }

  @Test
  fun `a broken connector gives a failure with its message`(): Unit = timeoutRunBlocking {
    val environment = FakeEnvironment(
      listOf(dockerConnection),
      FakeProvider(DOCKER_PROVIDER_ID) { throw IllegalStateException("A broken connector") },
    )
    val tab = tab(environment)
    val id = rootPathOf(dockerConnection, dockerWeb)

    assertEquals(
      ContainerFailure("Cannot stop", "The IDE cannot stop the container a1b2c3d4e5f6.", listOf("A broken connector")),
      tab.stopContainer(id),
    )
  }

  @Test
  fun `a start or a stop propagates cancellation`(): Unit = timeoutRunBlocking {
    val operations = StateOperations(listOf(dockerWeb))
    operations.stopResult = { throw CancellationException("The user closed the dialog") }
    val tab = tab(stateEnvironment(operations))

    assertThrows<CancellationException> { tab.stopContainer(rootPathOf(dockerConnection, dockerWeb)) }
  }

  @Test
  fun `the session of a root tells whether a stop ends an IJent session`(): Unit = timeoutRunBlocking {
    val operations = StateOperations(listOf(dockerWeb))
    val session = FakeSession()
    val tab = tab(stateEnvironment(operations), shellOpeningStarter { session.session })
    val virtual = tab.getRoots().single()
    assertFalse(tab.hasSession(virtual.id))

    tab.mountVirtualRoot(virtual)
    assertTrue(tab.hasSession(virtual.id))
    assertNull(tab.stopContainer(virtual.id))

    // The session ends with the container.
    session.isRunning = false
    assertFalse(tab.hasSession(virtual.id))
    assertFalse(tab.hasSession("/home/user"))
  }

  @Test
  fun `a container that stops stays a root, and after a new start a mount works`(): Unit = timeoutRunBlocking {
    val operations = StateOperations(listOf(dockerWeb))
    val session = FakeSession()
    val starts = AtomicInteger()
    val tab = tab(stateEnvironment(operations), shellOpeningStarter { starts.incrementAndGet(); session.session })
    val running = tab.getRoots().single()
    assertEquals("Local Docker", running.presentation.comment)

    // The container stops. The chooser lists again and keeps the root.
    operations.listed = listOf(dockerWeb.copy(state = ContainerState.NOT_RUNNING))
    val stopped = tab.getRoots().single()
    assertEquals(running.id, stopped.id)
    assertNull(stopped.path)
    assertEquals("Stopped", stopped.presentation.comment)
    assertSame(AllIcons.FileTypes.Docker, stopped.presentation.icon)
    assertNull(tab.rootInfoOf(stopped.id))

    // The container runs again. The next listing shows a running root, and a mount of the root deploys.
    operations.listed = listOf(dockerWeb)
    val again = tab.getRoots().single()
    assertEquals(running, again)
    assertEquals(Path.of(again.id), tab.mountVirtualRoot(again))
    assertEquals(1, starts.get())
    assertEquals(Path.of(again.id), tab.getRoots().single().path)
  }

  @Test
  fun `a successful start of a container that still does not run gives the failure Container not running`(): Unit = timeoutRunBlocking {
    // The engine reports a success of the start, but the inspect operation of the deployment still shows a stopped container.
    val operations = StateOperations(listOf(dockerStopped))
    val tab = tab(stateEnvironment(operations), shellOpeningStarter { throw AssertionError("Unexpected deployment") })
    val stopped = tab.getRoots().single()
    assertEquals("Stopped", stopped.presentation.comment)

    assertNull(tab.mountVirtualRoot(stopped))

    assertEquals(listOf("start ${dockerStopped.ref.nativeKey}"), operations.calls)
    // The failure stays on each next listing of the stopped root and wins over the comment Stopped.
    repeat(2) {
      val failed = tab.getRoots().single()
      assertNull(failed.path)
      assertEquals("Container not running", failed.presentation.comment)
      assertSame(AllIcons.General.Error, failed.presentation.icon)
    }
  }

  @Test
  fun `a mount of a stopped root starts the container, and a mount of a running root starts nothing`(): Unit = timeoutRunBlocking {
    val operations = StateOperations(listOf(dockerStopped, dockerWeb))
    val events = mutableListOf<String>()
    operations.startResult = {
      events += "start"
      operations.listed = listOf(dockerStopped.copy(state = ContainerState.RUNNING), dockerWeb)
      EngineResult.Success(Unit)
    }
    val session = FakeSession()
    val tab = tab(stateEnvironment(operations), shellOpeningStarter { events += "deploy"; session.session })
    val roots = tab.getRoots()
    val stopped = roots.single { it.presentation.presentableName == "stopped-db" }
    val running = roots.single { it.presentation.presentableName == "web" }

    assertEquals(Path.of(stopped.id), tab.mountVirtualRoot(stopped))

    assertEquals(listOf("start", "deploy"), events)
    assertEquals(listOf("start ${dockerStopped.ref.nativeKey}"), operations.calls)

    assertEquals(Path.of(running.id), tab.mountVirtualRoot(running))
    assertEquals(listOf("start ${dockerStopped.ref.nativeKey}"), operations.calls)
  }

  @Test
  fun `a failed start gives no deployment and the failure shows on the root`(): Unit = timeoutRunBlocking {
    val operations = StateOperations(listOf(dockerStopped))
    operations.startResult = { EngineResult.Failure(1, "Error response from daemon: cannot start\n") }
    val tab = tab(stateEnvironment(operations), shellOpeningStarter { throw AssertionError("Unexpected deployment") })
    val stopped = tab.getRoots().single()

    assertNull(tab.mountVirtualRoot(stopped))

    val failed = tab.getRoots().single()
    assertEquals("Cannot start", failed.presentation.comment)
    assertSame(AllIcons.General.Error, failed.presentation.icon)
    assertNull(failed.path)
    assertEquals(listOf("start ${dockerStopped.ref.nativeKey}"), operations.calls)

    val error = assertThrows<ContainerEelUnavailableException> { tab.mount(Path.of(stopped.id)) }
    assertEquals("Cannot start", error.failure.summary)
    assertEquals(listOf("Error response from daemon: cannot start"), error.failure.details)
  }

  @Test
  fun `a mount of the path of a stopped container starts the container first`(): Unit = timeoutRunBlocking {
    val operations = StateOperations(listOf(dockerStopped))
    val events = mutableListOf<String>()
    operations.startResult = {
      events += "start"
      operations.listed = listOf(dockerStopped.copy(state = ContainerState.RUNNING))
      EngineResult.Success(Unit)
    }
    val session = FakeSession()
    val tab = tab(stateEnvironment(operations), shellOpeningStarter { events += "deploy"; session.session })
    val stopped = tab.getRoots().single()

    tab.mount(Path.of(stopped.id))

    assertEquals(listOf("start", "deploy"), events)
    assertEquals(MountStatus.Mounted, tab.getMountStatus(Path.of(stopped.id)))
  }

  @Test
  fun `a cancelled start leaves no failure and the next mount starts again`(): Unit = timeoutRunBlocking {
    val operations = StateOperations(listOf(dockerStopped))
    val starting = Channel<Unit>(Channel.UNLIMITED)
    // The first start waits until the cancel of the user. The second start ends.
    operations.startResult = {
      if (operations.calls.size == 1) {
        starting.send(Unit)
        awaitCancellation()
      }
      operations.listed = listOf(dockerStopped.copy(state = ContainerState.RUNNING))
      EngineResult.Success(Unit)
    }
    val attempts = AtomicInteger()
    val progress = ContainerProgress { _, task ->
      if (attempts.incrementAndGet() > 1) {
        task()
        true
      }
      else {
        coroutineScope {
          val running = launch { task() }
          starting.receive()
          running.cancelAndJoin()
          false
        }
      }
    }
    val deployments = AtomicInteger()
    val session = FakeSession()
    val tab = tab(stateEnvironment(operations), shellOpeningStarter { deployments.incrementAndGet(); session.session }, progress = progress)
    val stopped = tab.getRoots().single()

    assertNull(tab.mountVirtualRoot(stopped))

    assertEquals(0, deployments.get())
    val afterCancel = tab.getRoots().single()
    assertEquals("Stopped", afterCancel.presentation.comment)
    assertSame(AllIcons.FileTypes.Docker, afterCancel.presentation.icon)
    assertNull(afterCancel.path)

    assertEquals(Path.of(stopped.id), tab.mountVirtualRoot(afterCancel))

    assertEquals(1, deployments.get())
    assertEquals(List(2) { "start ${dockerStopped.ref.nativeKey}" }, operations.calls)
  }

  // endregion
}
