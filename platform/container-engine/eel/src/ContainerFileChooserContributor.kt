// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.icons.AllIcons
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileChooser.universal.FileWatcherAdapter
import com.intellij.openapi.fileChooser.universal.UniversalFileChooserContributor
import com.intellij.openapi.fileChooser.universal.UniversalFileChooserContributor.MountStatus
import com.intellij.openapi.fileChooser.universal.UniversalFileChooserContributor.Presentation
import com.intellij.openapi.fileChooser.universal.UniversalFileChooserContributor.Root
import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.containerEngine.ContainerSnapshot
import com.intellij.platform.containerEngine.ContainerState
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineConnectionId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.eel.ContainerEelDescriptor
import com.intellij.platform.eel.EelUnavailableException
import com.intellij.platform.eel.impl.fileChooser.EelFileWatcherAdapter
import com.intellij.platform.eel.provider.getResolvedEelMachine
import com.intellij.platform.eel.provider.toEelApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import javax.swing.Icon
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The extension `com.intellij.universalFileChooserContributor`: the "Containers" tab of the universal file chooser.
 *
 * The tab shows the running and the stopped containers of the saved engine connections, see [ContainerFileChooserTab].
 *
 * Known limitation: when the Docker plugin is loaded, a container can appear in the Docker tab and in this tab.
 * The two tabs give different root paths for the same container. The Docker tab uses a path of the Docker plugin,
 * and this tab uses a path with a [com.intellij.platform.containerEngine.eel.EngineConnectionSelector].
 */
internal class ContainerFileChooserContributor private constructor(tab: ContainerFileChooserTab) : ContainerRootsContributor by tab {
  constructor() : this(
    ContainerFileChooserTab(
      PlatformContainerDeployEnvironment,
      PlatformContainerChooserSessions,
      CONTAINER_LIST_TIMEOUT,
      PlatformContainerProgress,
    )
  )
}

/**
 * Creates a new "Containers" tab, the same tab as [ContainerFileChooserContributor].
 *
 * A caller that shows the tab alone uses it, such as the Containers target of the "Connect to Remote" dialog.
 * Each call gives a new tab with its own mount failures, see [ContainerFileChooserTab].
 */
@ApiStatus.Internal
fun createContainerFileChooserContributor(): ContainerRootsContributor = ContainerFileChooserContributor()

/**
 * What the "Containers" tab knows about one running root of its last [UniversalFileChooserContributor.getRoots].
 *
 * @property connectionId the ID of the saved engine connection of the container.
 * @property connectionName the name of that connection.
 * @property image the image of the container, or null when the engine does not give it.
 * @property failure the last failed deployment in the container, or null when the root has no failure.
 */
@ApiStatus.Internal
data class ContainerRootInfo(
  val connectionId: EngineConnectionId,
  val connectionName: @NlsSafe String,
  val image: @NlsSafe String?,
  val failure: ContainerFailure?,
)

/**
 * A stopped container of the last [UniversalFileChooserContributor.getRoots]. The tab shows it as a virtual root.
 *
 * @property rootId the root ID that the container has when it runs, see [ContainerFileChooserTab].
 * A start or a stop of the container keeps this ID.
 * @property name the container name, or the short container ID when the name is empty.
 * @property image the image of the container, or null when the engine does not give it.
 * @property connectionId the ID of the saved engine connection of the container.
 * @property connectionName the name of that connection.
 */
@ApiStatus.Internal
data class ContainerStoppedInfo(
  val rootId: String,
  val name: @NlsSafe String,
  val image: @NlsSafe String?,
  val connectionId: EngineConnectionId,
  val connectionName: @NlsSafe String,
)

/**
 * The result of the last listing of the containers of one saved engine connection, see [ContainerRootsContributor.connectionStatuses].
 *
 * @property connectionId the ID of the saved engine connection.
 * @property connectionName the name of that connection.
 * @property runningContainers the number of running containers that the listing gave. It is 0 when the listing failed.
 * @property failure the reason of a failed listing, or null when the engine answered.
 * @property stoppedContainers the number of stopped containers that the listing gave. It is 0 when the listing failed.
 */
@ApiStatus.Internal
data class ContainerConnectionStatus(
  val connectionId: EngineConnectionId,
  val connectionName: @NlsSafe String,
  val runningContainers: Int,
  val failure: ContainerFailure?,
  val stoppedContainers: Int = 0,
)

/** The "Containers" tab of the universal file chooser, with the data of its roots. See [createContainerFileChooserContributor]. */
@ApiStatus.Internal
interface ContainerRootsContributor : UniversalFileChooserContributor {
  /**
   * Returns the data of the running root [rootId] of the last [getRoots], or null when the last listing did not give a running root.
   * So a stopped root gives null, see [stoppedContainers]. The comment of a failed root shows only [ContainerFailure.summary].
   */
  fun rootInfoOf(rootId: String): ContainerRootInfo?

  /**
   * Returns the status of each saved engine connection in the last [getRoots], in the saved order.
   * The list is empty before the first [getRoots]. The function does no I/O.
   */
  fun connectionStatuses(): List<ContainerConnectionStatus>

  /**
   * Returns the stopped containers of the last [getRoots], in the order of the roots. [getRoots] also gives them as virtual roots.
   * The list is empty before the first [getRoots]. The function does no I/O.
   */
  fun stoppedContainers(): List<ContainerStoppedInfo>

  /**
   * Starts the container of the root [rootId]. The container can be stopped or running. A start of a running container is a success.
   *
   * [rootId] is a root ID of [getRoots] or a [ContainerStoppedInfo.rootId].
   * The function inspects the container again and then starts it. It does not change the result of the last [getRoots].
   * Call [getRoots] again to see the new state.
   *
   * @return null on success, or the reason of the failure. An engine failure gives a failure and never throws. Cancellation propagates.
   */
  suspend fun startContainer(rootId: String): ContainerFailure?

  /**
   * Stops the container of the root [rootId], like [startContainer] starts it. A stop of a stopped container is a success.
   *
   * The stop ends a running IJent session in the container, see [hasSession]. The session end is an expected exit.
   * The next mount of the root deploys IJent again, after a start of the container.
   *
   * @return null on success, or the reason of the failure. An engine failure gives a failure and never throws. Cancellation propagates.
   */
  suspend fun stopContainer(rootId: String): ContainerFailure?

  /**
   * Returns true when the IDE has a running IJent session in the container of the root [rootId], for example for an open project.
   * The function does no I/O and deploys no IJent.
   */
  fun hasSession(rootId: String): Boolean
}

/**
 * The IJent sessions of the container roots. Production code uses [PlatformContainerChooserSessions]. A test gives a fake.
 */
internal interface ContainerChooserSessions {
  /** Returns true when the machine of [descriptor] has a running session. The function does no I/O and deploys no IJent. */
  fun isConnected(descriptor: ContainerEelDescriptor): Boolean

  /**
   * Deploys IJent in the container of [descriptor], or reuses the running session.
   *
   * @throws EelUnavailableException when the deployment fails.
   */
  suspend fun connect(descriptor: ContainerEelDescriptor)
}

/** Uses the machine of the Eel machine resolver, see [ContainerEelMachineResolver]. */
internal object PlatformContainerChooserSessions : ContainerChooserSessions {
  override fun isConnected(descriptor: ContainerEelDescriptor): Boolean = descriptor.getResolvedEelMachine()?.isConnected == true

  override suspend fun connect(descriptor: ContainerEelDescriptor) {
    descriptor.toEelApi()
  }
}

/**
 * The roots of the "Containers" tab: one root for each container of each saved engine connection, running or stopped.
 *
 * [getRoots] lists the containers of all connections at the same time, with [com.intellij.platform.containerEngine.ContainerOperations.list].
 * Each listing has the limit [listTimeout]. A connection that fails or does not answer in time gives no roots and a log line.
 * [connectionStatuses] gives the reason of the failure.
 * It also gives the numbers of running and stopped containers of each other connection.
 * The function does no other engine operation and deploys no IJent. It lists again on each call, so a new dialog shows new roots.
 *
 * A running container whose machine has a running session is a real root with its root path.
 * Each other container is a virtual root, so the tab opens without a deployment of IJent.
 * A stopped container is a virtual root with the comment "Stopped". So the chooser keeps a container that stops.
 * [mountVirtualRoot] and [mount] deploy IJent in the container. A stopped container of the last [getRoots] starts first.
 * The start and the deployment run in one cancellable progress with the name of the container, see [progress].
 * The universal file chooser shows only a wait cursor during a mount.
 * When the user cancels the progress, the start or the deployment stops, no failure message stays, and the root stays a virtual root.
 * The next mount starts and deploys again.
 *
 * The chooser shows no error of [mountVirtualRoot] to the user. So when the start or the deployment fails, [mountVirtualRoot] keeps the
 * [ContainerFailure]. Each next [getRoots] shows the root with an error icon and [ContainerFailure.summary] as the comment.
 * [rootInfoOf] gives the full failure of a running root. A healthy running root has the connection name as the comment.
 * The failure stays until the next mount attempt of the root, or until [getRoots] no longer lists the container.
 *
 * The root ID is the root path of the container, see [ContainerEelRoots.descriptorOf]. A stopped container has the same root ID.
 * So the ID stays the same when the container starts or stops. [stoppedContainers] gives the stopped roots of the last listing.
 *
 * The universal file chooser shows no status of a connection. When each saved connection failed, [getNoEntriesText] tells it.
 */
internal class ContainerFileChooserTab(
  private val environment: ContainerDeployEnvironment,
  private val sessions: ContainerChooserSessions,
  private val listTimeout: Duration,
  private val progress: ContainerProgress,
) : ContainerRootsContributor {
  /** The key is the root ID. The value is the last failed start or deployment of [mountVirtualRoot]. */
  private val mountFailures = ConcurrentHashMap<String, ContainerFailure>()

  /** The key is the root ID. The value is the running container of the last [getRoots]. [rootInfoOf] reads it. */
  private val listedContainers = ConcurrentHashMap<String, ListedContainer>()

  /** The statuses of the connections in the last [getRoots]. */
  @Volatile
  private var statuses: List<ContainerConnectionStatus> = emptyList()

  /** The stopped containers of the last [getRoots], in the order of the roots. */
  @Volatile
  private var stopped: List<ListedContainer> = emptyList()

  override val tabTitle: String
    get() = ContainerEngineEelBundle.message("file.chooser.tab.title")

  override suspend fun getRoots(): List<Root> = withContext(Dispatchers.IO) {
    val connections = environment.connections().orEmpty()
    val listings = coroutineScope {
      connections.map { connection -> async { listContainers(connection) } }.awaitAll()
    }
    statuses = listings.map { it.status }
    val containers = listings.flatMap { it.containers }.sortedWith(CONTAINER_ORDER)
    val running = containers.filter { it.isRunning }
    stopped = containers.filterNot { it.isRunning }
    mountFailures.keys.retainAll(containers.mapTo(HashSet()) { it.rootId })
    listedContainers.keys.retainAll(running.mapTo(HashSet()) { it.rootId })
    running.forEach { container -> listedContainers[container.rootId] = container }
    containers.map { container -> container.toRoot(mountFailures[container.rootId]) }
  }

  override fun rootInfoOf(rootId: String): ContainerRootInfo? {
    val container = listedContainers[rootId] ?: return null
    return ContainerRootInfo(container.connection.id, container.connection.name, container.snapshot.image, mountFailures[rootId])
  }

  override fun connectionStatuses(): List<ContainerConnectionStatus> = statuses

  override fun stoppedContainers(): List<ContainerStoppedInfo> =
    stopped.map { ContainerStoppedInfo(it.rootId, it.name, it.snapshot.image, it.connection.id, it.connection.name) }

  override suspend fun startContainer(rootId: String): ContainerFailure? = changeState(rootId, StateChange.START)

  override suspend fun stopContainer(rootId: String): ContainerFailure? = changeState(rootId, StateChange.STOP)

  override fun hasSession(rootId: String): Boolean {
    val descriptor = ContainerEelRoots.descriptorOfPath(rootId) ?: return false
    return sessions.isConnected(descriptor)
  }

  private enum class StateChange { START, STOP }

  /** Resolves the container of [rootId] in any state and runs [change]. Each failure gives a [ContainerFailure] and a log line. */
  private suspend fun changeState(rootId: String, change: StateChange): ContainerFailure? = withContext(Dispatchers.IO) {
    val descriptor = ContainerEelRoots.descriptorOfPath(rootId)
    val name = knownName(rootId) ?: descriptor?.containerId ?: rootId
    val failure = when (descriptor) {
      null -> change.failure(name, null, emptyList())
      else -> try {
        runStateChange(descriptor, change)
      }
      catch (e: ContainerEelUnavailableException) {
        change.failure(name, e.failure.headline, e.failure.details)
      }
      catch (e: Exception) {
        rethrowControlFlowException(e)
        LOG.warn("Cannot change the state of the container root $rootId", e)
        change.failure(name, null, listOfNotNull(e.message))
      }
    }
    if (failure != null) {
      LOG.info("Cannot change the state of the container root $rootId: ${failure.text}")
    }
    failure
  }

  /**
   * Returns null when the engine did [change], or the failure with the result of the engine.
   *
   * @throws ContainerEelUnavailableException when [resolveContainer] fails.
   */
  private suspend fun runStateChange(descriptor: ContainerEelDescriptor, change: StateChange): ContainerFailure? {
    val container = resolveContainer(descriptor, environment)
    val result = when (change) {
      StateChange.START -> container.operations.start(container.snapshot.ref)
      StateChange.STOP -> container.operations.stop(container.snapshot.ref)
    }
    val cause = when (result) {
      is EngineResult.Success -> return null
      EngineResult.Unsupported -> ContainerFailure(
        summaryOf(ContainerEelUnavailableException.Reason.UNSUPPORTED),
        ContainerEngineEelBundle.message("container.state.change.unsupported", container.connection.name),
      )
      is EngineResult.MissingPrerequisite ->
        ContainerFailure(summaryOf(ContainerEelUnavailableException.Reason.MISSING_PREREQUISITE), result.reason)
      EngineResult.MissingContainer -> missingContainer(container.connection, descriptor).failure
      is EngineResult.Failure -> result.toContainerFailure(container.connection)
    }
    return change.failure(container.name, cause.headline, cause.details)
  }

  /** Returns the failure of [this] change of the container [name]. The headline tells the change and then [causeHeadline]. */
  private fun StateChange.failure(name: @NlsSafe String, causeHeadline: @Nls String?, details: List<@NlsSafe String>): ContainerFailure {
    val summary: @Nls String
    val action: @Nls String
    when (this) {
      StateChange.START -> {
        summary = ContainerEngineEelBundle.message("container.summary.start.failed")
        action = ContainerEngineEelBundle.message("container.start.failed", name)
      }
      StateChange.STOP -> {
        summary = ContainerEngineEelBundle.message("container.summary.stop.failed")
        action = ContainerEngineEelBundle.message("container.stop.failed", name)
      }
    }
    return ContainerFailure(summary, if (causeHeadline == null) action else "$action $causeHeadline", details)
  }

  /** Returns the name of the container [rootId] in the last [getRoots], or null when the last listing did not give the container. */
  private fun knownName(rootId: String): @NlsSafe String? =
    (listedContainers[rootId] ?: stopped.firstOrNull { it.rootId == rootId })?.name

  override suspend fun getFilteredRoots(path: Path): List<Root> {
    val descriptor = descriptorOrNull(path) ?: return emptyList()
    return getRoots().filter { it.id == descriptor.rootPathString }
  }

  override fun ownsPath(path: Path): Boolean = descriptorOrNull(path) != null

  override suspend fun getMountStatus(path: Path): MountStatus {
    val descriptor = descriptorOrNull(path) ?: return MountStatus.Unmounted
    return if (sessions.isConnected(descriptor)) MountStatus.Mounted else MountStatus.Unmounted
  }

  /**
   * Deploys IJent in the container of [path]. A stopped container of the last [getRoots] starts first.
   * When the user cancels the progress, the function returns, and the next
   * [getRoots] shows the container as a virtual root. The function removes the mount failure of the root at its start.
   *
   * @throws EelUnavailableException when the start or the deployment fails. The chooser shows the message on the root.
   */
  override suspend fun mount(path: Path) {
    val descriptor = descriptorOrNull(path) ?: return
    mountFailures.remove(descriptor.rootPathString)
    val name = knownName(descriptor.rootPathString) ?: descriptor.containerId
    if (!progress.run(name) { startAndConnect(descriptor) }) {
      LOG.info("The user cancelled the deployment in the container root ${descriptor.rootPathString}")
    }
  }

  /**
   * Starts a stopped container of the last [getRoots] and deploys IJent in it.
   * Returns null when the start or the deployment fails or the user cancels the progress. Only a failure leaves a message, see [getRoots].
   */
  override suspend fun mountVirtualRoot(virtualRoot: Root): Path? {
    val descriptor = ContainerEelRoots.descriptorOfPath(virtualRoot.id) ?: return null
    mountFailures.remove(virtualRoot.id)
    try {
      if (!progress.run(virtualRoot.presentation.presentableName) { startAndConnect(descriptor) }) {
        LOG.info("The user cancelled the deployment in the container root ${virtualRoot.id}")
        return null
      }
    }
    catch (e: ContainerEelUnavailableException) {
      LOG.warn("Cannot open the container root ${virtualRoot.id}", e)
      mountFailures[virtualRoot.id] = e.failure
      return null
    }
    catch (e: EelUnavailableException) {
      LOG.warn("Cannot open the container root ${virtualRoot.id}", e)
      mountFailures[virtualRoot.id] = ContainerFailure(ContainerEngineEelBundle.message("container.summary.unknown"), e.localizedMessage ?: e.message)
      return null
    }
    return Path.of(descriptor.rootPathString)
  }

  /**
   * Starts the container of [descriptor] when the last [getRoots] listed it as stopped, and then deploys IJent in it.
   * A running container gets no engine call before the deployment.
   *
   * @throws ContainerEelUnavailableException when the start fails.
   * @throws EelUnavailableException when the deployment fails.
   */
  private suspend fun startAndConnect(descriptor: ContainerEelDescriptor) {
    if (stopped.any { it.rootId == descriptor.rootPathString }) {
      val failure = changeState(descriptor.rootPathString, StateChange.START)
      if (failure != null) {
        throw ContainerEelUnavailableException(ContainerEelUnavailableException.Reason.FAILURE, failure, null)
      }
    }
    sessions.connect(descriptor)
  }

  override fun getFileWatcherAdapter(): FileWatcherAdapter = EelFileWatcherAdapter()

  override fun getCustomLoadingText(): @Nls String = ContainerEngineEelBundle.message("file.chooser.loading")

  /** The text tells that no connection is saved, that each connection of the last [getRoots] failed, or that no container exists. */
  override fun getNoEntriesText(): @Nls String {
    val lastStatuses = statuses
    return when {
      environment.connections().isNullOrEmpty() -> ContainerEngineEelBundle.message("file.chooser.no.connections")
      lastStatuses.isNotEmpty() && lastStatuses.all { it.failure != null } -> ContainerEngineEelBundle.message("file.chooser.engines.unavailable")
      else -> ContainerEngineEelBundle.message("file.chooser.no.containers")
    }
  }

  private class ListedContainer(val connection: EngineConnection, val snapshot: ContainerSnapshot, val descriptor: ContainerEelDescriptor) {
    val rootId: String get() = descriptor.rootPathString

    val isRunning: Boolean
      get() = when (snapshot.state) {
        ContainerState.RUNNING -> true
        ContainerState.NOT_RUNNING -> false
      }

    val name: @NlsSafe String get() = snapshot.name.removePrefix("/").ifEmpty { descriptor.containerId }
  }

  /** The containers of [connection] in one listing, or the reason of a failed listing. */
  private class ConnectionListing(val connection: EngineConnection, val containers: List<ListedContainer>, val failure: ContainerFailure?) {
    val running: List<ListedContainer> = containers.filter { it.isRunning }

    val stopped: List<ListedContainer> = containers.filterNot { it.isRunning }

    val status: ContainerConnectionStatus
      get() = ContainerConnectionStatus(connection.id, connection.name, running.size, failure, stopped.size)
  }

  /** Returns the containers of [connection] in each state. A failure gives no container, the reason of the failure and a log line. */
  private suspend fun listContainers(connection: EngineConnection): ConnectionListing {
    val provider = environment.findProvider(connection.providerId)
    if (provider == null) {
      LOG.debug { "The IDE has no provider ${connection.providerId} for the connection ${connection.id}" }
      val headline = ContainerEngineEelBundle.message("container.provider.not.found", connection.name, connection.providerId.value)
      return failed(connection, ContainerFailure(summaryOf(ContainerEelUnavailableException.Reason.PROVIDER_NOT_FOUND), headline))
    }
    val result = try {
      withTimeoutOrNull(listTimeout) {
        when (val operations = provider.operations(connection)) {
          is EngineResult.Success -> operations.value.list()
          EngineResult.Unsupported -> EngineResult.Unsupported
          is EngineResult.MissingPrerequisite -> operations
          EngineResult.MissingContainer -> EngineResult.MissingContainer
          is EngineResult.Failure -> operations
        }
      }
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      LOG.warn("Cannot list the containers of the connection ${connection.id}", e)
      val headline = ContainerEngineEelBundle.message("container.list.failed")
      return failed(connection, ContainerFailure(summaryOf(ContainerEelUnavailableException.Reason.FAILURE), headline, listOfNotNull(e.message)))
    }
    if (result == null) {
      LOG.warn("The connection ${connection.id} did not list its containers in $listTimeout")
      val seconds = listTimeout.inWholeSeconds.coerceAtLeast(1).toString()
      val headline = ContainerEngineEelBundle.message("container.list.timeout", seconds)
      return failed(connection, ContainerFailure(ContainerEngineEelBundle.message("container.summary.no.answer"), headline))
    }
    val failure = when (result) {
      is EngineResult.Success -> return ConnectionListing(connection, result.value.mapNotNull { snapshot -> listed(connection, snapshot) }, null)
      EngineResult.Unsupported -> ContainerFailure(
        summaryOf(ContainerEelUnavailableException.Reason.UNSUPPORTED),
        ContainerEngineEelBundle.message("container.list.unsupported"),
      )
      is EngineResult.MissingPrerequisite -> ContainerFailure(summaryOf(ContainerEelUnavailableException.Reason.MISSING_PREREQUISITE), result.reason)
      // The list operation names no container, so the engine must not give this result.
      EngineResult.MissingContainer -> ContainerFailure(
        summaryOf(ContainerEelUnavailableException.Reason.FAILURE),
        ContainerEngineEelBundle.message("container.list.failed"),
      )
      is EngineResult.Failure -> result.toContainerFailure(connection)
    }
    LOG.debug { "Cannot list the containers of the connection ${connection.id}: ${describe(result)}" }
    return failed(connection, failure)
  }

  private fun failed(connection: EngineConnection, failure: ContainerFailure): ConnectionListing =
    ConnectionListing(connection, emptyList(), failure)

  private fun listed(connection: EngineConnection, snapshot: ContainerSnapshot): ListedContainer? {
    val descriptor = ContainerEelRoots.descriptorOf(connection.providerId, snapshot.ref.nativeKey, connection.id) ?: return null
    return ListedContainer(connection, snapshot, descriptor)
  }

  /** A stopped container is always a virtual root. Its comment is "Stopped", and a [failure] replaces the comment of each root. */
  private fun ListedContainer.toRoot(failure: ContainerFailure?): Root {
    val icon: Icon = if (failure != null) AllIcons.General.Error else CONTAINER_ICON
    val stateComment = if (isRunning) connection.name else ContainerEngineEelBundle.message("file.chooser.root.stopped")
    return Root(
      id = rootId,
      presentation = Presentation(presentableName = name, icon = icon, comment = failure?.summary ?: stateComment),
      path = if (isRunning && sessions.isConnected(descriptor)) Path.of(rootId) else null,
    )
  }

  private companion object {
    private val LOG = logger<ContainerFileChooserTab>()

    /** The order of the roots: by the container name, and then by the connection name. Both comparisons ignore the case. */
    private val CONTAINER_ORDER: Comparator<ListedContainer> =
      compareBy<ListedContainer, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.connection.name }

    /** The platform has no icon of a Podman container. The Docker file type icon is the closest container icon of the platform. */
    private val CONTAINER_ICON: Icon get() = AllIcons.FileTypes.Docker

    /** Returns the descriptor of the root of [path] when this module serves it, else null. The function does no I/O and never throws. */
    private fun descriptorOrNull(path: Path): ContainerEelDescriptor? =
      try {
        ContainerEelRoots.descriptorOfPath(path.invariantSeparatorsPathString)
      }
      catch (e: Exception) {
        rethrowControlFlowException(e)
        null
      }

    private fun describe(result: EngineResult<*>): String =
      when (result) {
        is EngineResult.Success -> "success"
        EngineResult.Unsupported -> "the list operation is not supported"
        is EngineResult.MissingPrerequisite -> result.reason
        EngineResult.MissingContainer -> "no container"
        is EngineResult.Failure -> "exit code ${result.exitCode}: ${result.stderr.trim()}"
      }
  }
}

/**
 * The limit of one list operation of [ContainerFileChooserTab.getRoots].
 *
 * We chose 10 seconds at random. A local engine lists its containers in less than one second.
 * An engine on a remote host or in a stopped virtual machine can take some seconds or never answer.
 * The limit keeps such an engine from blocking the tab. No benchmark backs this value, so you can change it freely.
 */
internal val CONTAINER_LIST_TIMEOUT: Duration = 10.seconds

