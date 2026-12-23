// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.AnAction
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
import com.intellij.platform.containerEngine.EngineCliPaths
import com.intellij.platform.containerEngine.EngineCliTimeout
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineConnectionKey
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.eel.ContainerEelDescriptor
import com.intellij.platform.eel.EelUnavailableException
import com.intellij.platform.eel.impl.fileChooser.EelFileWatcherAdapter
import com.intellij.platform.eel.provider.getResolvedEelMachine
import com.intellij.platform.eel.provider.toEelApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import javax.swing.Icon
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The extension `com.intellij.universalFileChooserContributor`: the "Containers" tab of the universal file chooser.
 *
 * The tab shows the running and the stopped containers of the engines that the user did not hide, see [ContainerFileChooserTab].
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
      { ContainerEngineViewState.getInstance().hiddenEngines },
      { EngineCliPaths.getInstanceOrNull()?.customExecutables ?: MutableStateFlow(emptyMap()) },
      { providerId, isHidden -> ContainerEngineViewState.getInstance().setHidden(providerId, isHidden) },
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
 * @property providerId the ID of the provider of the engine. Two providers can have the same key.
 * @property connectionKey the key of the engine of the container.
 * @property connectionName the name of the engine with its context, for example `Docker · desktop-linux`. See `engineDisplayName`.
 * @property image the image of the container, or null when the engine does not give it.
 * @property failure the last failed deployment in the container, or null when the root has no failure.
 */
@ApiStatus.Internal
data class ContainerRootInfo(
  val providerId: EngineProviderId,
  val connectionKey: EngineConnectionKey,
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
 * @property providerId the ID of the provider of the engine.
 * @property connectionKey the key of the engine of the container.
 * @property connectionName the name of the engine with its context.
 */
@ApiStatus.Internal
data class ContainerStoppedInfo(
  val rootId: String,
  val name: @NlsSafe String,
  val image: @NlsSafe String?,
  val providerId: EngineProviderId,
  val connectionKey: EngineConnectionKey,
  val connectionName: @NlsSafe String,
)

/**
 * The result of the last listing of the containers of one engine, see [ContainerRootsContributor.connectionStatuses].
 *
 * @property providerId the ID of the provider of the engine.
 * @property connectionKey the key of the engine.
 * @property connectionName the name of the engine with its context, for example `Docker · desktop-linux`.
 * @property runningContainers the number of running containers that the listing gave.
 * It is 0 when the listing failed or the engine is hidden.
 * @property failure the reason of a failed listing, or null when the engine answered or is hidden.
 * @property stoppedContainers the number of stopped containers that the listing gave.
 * It is 0 when the listing failed or the engine is hidden.
 * @property engineName the name of the engine without its context, for example `Docker`.
 * @property context the current context of the tool, or null when the engine has no context or the tool gave no answer.
 * @property isHidden true when the user hid the engine. The tab does not list the containers of a hidden engine.
 */
@ApiStatus.Internal
data class ContainerConnectionStatus(
  val providerId: EngineProviderId,
  val connectionKey: EngineConnectionKey,
  val connectionName: @NlsSafe String,
  val runningContainers: Int,
  val failure: ContainerFailure?,
  val stoppedContainers: Int = 0,
  val engineName: @NlsSafe String = connectionName,
  val context: @NlsSafe String? = null,
  val isHidden: Boolean = false,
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
   * Returns the status of each engine with a CLI in the last [getRoots], in the order of the providers. A hidden engine has a status too.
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
 * The roots of the "Containers" tab: one root for each container of each engine that the user did not hide, running or stopped.
 *
 * The engines are the engines of the providers in the local environment, one for each provider, with the current context of its tool.
 * See [ContainerDeployEnvironment.listEngines]. [getRoots] runs the tool defaults at the same time, each with the limit [listTimeout].
 * Then it lists the containers of all engines at the same time, with [com.intellij.platform.containerEngine.ContainerOperations.list].
 * Each listing has the limit [listTimeout]. An engine that fails or does not answer in time gives no container and a log line.
 * [connectionStatuses] gives the reason of the failure.
 * It also gives the numbers of running and stopped containers of each other engine.
 * A hidden engine gets no container listing. Its status has [ContainerConnectionStatus.isHidden].
 * The function does no other engine operation and deploys no IJent. It lists again on each call, so a new dialog shows new roots.
 *
 * An engine that cannot list gives one more root after the containers. It has the warning icon, the engine name,
 * and the comment `<context> · <summary>`, or the summary alone when the engine has no context.
 * Its ID is [ENGINE_ROOT_ID_PREFIX] and the provider ID. It is no container path, so [mountVirtualRoot] returns null for it.
 * [mountVirtualRoot] drops the failure that the tool default of that engine kept, and the chooser then loads the roots again.
 * This expand is an explicit retry, so the load calls the tool again.
 * A plain refresh within [TOOL_DEFAULT_TTL] can still show the kept failure.
 *
 * The comment of a container root has one form: the engine name with its context, for example `Docker · desktop-linux`.
 * A stopped container adds `Stopped`. A root with a failed mount adds the summary of the failure.
 *
 * A running container whose machine has a running session is a real root with its root path.
 * Each other container is a virtual root, so the tab opens without a deployment of IJent.
 * A stopped container is a virtual root. So the chooser keeps a container that stops.
 * [mountVirtualRoot] and [mount] deploy IJent in the container. A stopped container of the last [getRoots] starts first.
 * The start and the deployment run in one cancellable progress with the name of the container, see [progress].
 * The universal file chooser shows only a wait cursor during a mount.
 * When the user cancels the progress, the start or the deployment stops, no failure message stays, and the root stays a virtual root.
 * The next mount starts and deploys again.
 *
 * The chooser shows no error of [mountVirtualRoot] to the user. It also shows no message of [mount] for a root that is virtual in the tree.
 * So when the start or the deployment fails, both functions keep the [ContainerFailure].
 * Each next [getRoots] shows the root with an error icon and the summary of the failure in the comment.
 * [rootInfoOf] gives the full failure of a running root.
 * The failure stays until the next mount attempt of the root, until [getRoots] no longer lists the container,
 * or until [getRoots] finds a running session. A file operation on a path of the container can also start the session.
 *
 * The root ID is the root path of the container, see [ContainerEelRoots.descriptorOf]. A stopped container has the same root ID.
 * So the ID stays the same when the container starts or stops. [stoppedContainers] gives the stopped roots of the last listing.
 *
 * [getNoEntriesText] tells that no engine has a CLI, that the user hid each engine, or that no container exists.
 * [rootChanges] gives one value for each later change of the hidden engines, of the custom CLI paths, or of a current context.
 * A refresh of a tool default in the background can give another current context than the answer that the last [getRoots] used.
 *
 * [getToolbarActions] gives the row of switches that hides and shows the engines, see [ContainerEngineToggleAction].
 * It gives no action when [setEngineHidden] is null.
 *
 * The tab reads the three sources below at the first use. So a constructor call looks up no service.
 *
 * @param hiddenEngines gives the IDs of the providers of the hidden engines.
 * @param cliPaths gives the custom CLI paths. [rootChanges] gives a value when they change during a collection.
 * @param setEngineHidden hides the engine of a provider when the second argument is true, and shows it otherwise.
 * The switches of the toolbar call it. Null gives a tab with no switches.
 */
internal class ContainerFileChooserTab(
  private val environment: ContainerDeployEnvironment,
  private val sessions: ContainerChooserSessions,
  private val listTimeout: Duration,
  private val progress: ContainerProgress,
  hiddenEngines: () -> StateFlow<Set<EngineProviderId>> = { MutableStateFlow(emptySet()) },
  cliPaths: () -> StateFlow<Map<EngineProviderId, String>> = { MutableStateFlow(emptyMap()) },
  private val setEngineHidden: ((EngineProviderId, Boolean) -> Unit)? = null,
) : ContainerRootsContributor {
  private val hiddenSet: StateFlow<Set<EngineProviderId>> by lazy(hiddenEngines)

  private val pathMap: StateFlow<Map<EngineProviderId, String>> by lazy(cliPaths)

  /** The key is the root ID. The value is the last failed start or deployment of [mount] or [mountVirtualRoot]. */
  private val mountFailures = ConcurrentHashMap<String, ContainerFailure>()

  /**
   * The data of the last [getRoots].
   *
   * @property running the running containers by root ID. [rootInfoOf] reads it.
   * @property stopped the stopped containers, in the order of the roots.
   * @property statuses the statuses of the engines.
   */
  private class TabState(
    val running: Map<String, ListedContainer>,
    val stopped: List<ListedContainer>,
    val statuses: List<ContainerConnectionStatus>,
  ) {
    /** Returns the state with [container] as the data of its root. The container is in one set only. */
    fun with(container: ListedContainer): TabState {
      val others = stopped.filterNot { it.rootId == container.rootId }
      return if (container.isRunning) {
        TabState(running + (container.rootId to container), others, statuses)
      }
      else {
        val isNew = others.size == stopped.size
        val replaced = if (isNew) stopped + container else stopped.map { if (it.rootId == container.rootId) container else it }
        TabState(running - container.rootId, replaced, statuses)
      }
    }
  }

  /** The state of the last [getRoots]. A listing replaces it with one write, and [getFilteredRoots] updates it atomically. */
  private val state = AtomicReference(TabState(emptyMap(), emptyList(), emptyList()))

  override val tabTitle: String
    get() = ContainerEngineEelBundle.message("file.chooser.tab.title")

  /** The statuses of the last [getRoots]. The switches of the toolbar follow it. */
  private val statusFlow = MutableStateFlow<List<ContainerConnectionStatus>>(emptyList())

  /**
   * Each collection starts with the hidden engines and the CLI paths of its start, and then it compares each value with its own last value.
   * So a replayed value gives no reload, and two dialogs that share this tab do not share their marks.
   * The chooser collects before its first load.
   */
  override fun rootChanges(): Flow<Unit> = flow {
    var seenHidden = hiddenSet.value
    var seenPaths = pathMap.value
    emitAll(
      merge(
        hiddenSet.filter { it != seenHidden }.onEach { seenHidden = it }.map { },
        pathMap.filter { it != seenPaths }.onEach { seenPaths = it }.map { },
        environment.toolDefaultChanges,
      )
    )
  }

  override suspend fun getRoots(): List<Root> = withContext(Dispatchers.IO) {
    val hidden = hiddenSet.value
    val listings = environment.listEngines(listTimeout) { engine -> listContainers(engine, engine.provider.id in hidden) }.map { it.second }
    val containers = listings.flatMap { it.containers }.sortedWith(CONTAINER_ORDER)
    mountFailures.keys.retainAll(containers.mapTo(HashSet()) { it.rootId })
    state.set(
      TabState(
        running = containers.filter { it.isRunning }.associateBy { it.rootId },
        stopped = containers.filterNot { it.isRunning },
        statuses = listings.map { it.status },
      )
    )
    statusFlow.value = state.get().statuses
    containers.map { it.toRoot(currentFailureOf(it)) } + listings.mapNotNull { it.toFailedRoot() }
  }

  /** Returns the kept failure of [container]. A running session makes the failure obsolete, so the function then removes it. */
  private fun currentFailureOf(container: ListedContainer): ContainerFailure? {
    if (sessions.isConnected(container.descriptor)) mountFailures.remove(container.rootId)
    return mountFailures[container.rootId]
  }

  override fun rootInfoOf(rootId: String): ContainerRootInfo? {
    val container = state.get().running[rootId] ?: return null
    val connection = container.connection
    return ContainerRootInfo(connection.providerId, container.key, connection.name, container.snapshot.image, mountFailures[rootId])
  }

  override fun connectionStatuses(): List<ContainerConnectionStatus> = state.get().statuses

  override fun getToolbarActions(): List<AnAction> {
    val setHidden = setEngineHidden ?: return emptyList()
    return listOf(ContainerEngineToggleAction(::connectionStatuses, statusFlow.map { }, hiddenSet, setHidden))
  }

  override fun stoppedContainers(): List<ContainerStoppedInfo> =
    state.get().stopped.map {
      ContainerStoppedInfo(it.rootId, it.name, it.snapshot.image, it.connection.providerId, it.key, it.connection.name)
    }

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
      is EngineResult.MissingPrerequisite -> result.toContainerFailure()
      EngineResult.MissingContainer -> missingContainer(container.connection, descriptor).failure
      is EngineResult.Failure -> result.toContainerFailure(container.engineName)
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
    state.get().let { it.running[rootId] ?: it.stopped.firstOrNull { container -> container.rootId == rootId } }?.name

  override suspend fun getFilteredRoots(path: Path): List<Root> {
    val descriptor = descriptorOrNull(path) ?: return emptyList()
    val resolved = try {
      withContext(Dispatchers.IO) { withTimeoutOrNull(listTimeout) { resolveContainer(descriptor, environment) } }
    }
    catch (e: ContainerEelUnavailableException) {
      LOG.debug { "Cannot resolve the container root ${descriptor.rootPathString}: ${e.failure.text}" }
      return emptyList()
    }
    if (resolved == null) {
      LOG.debug { "The container root ${descriptor.rootPathString} did not resolve in $listTimeout" }
      return emptyList()
    }
    val container = ListedContainer(resolved.connection, resolved.snapshot, descriptor)
    state.updateAndGet { it.with(container) }
    return listOf(container.toRoot(currentFailureOf(container)))
  }

  override fun ownsPath(path: Path): Boolean = descriptorOrNull(path) != null

  override suspend fun getMountStatus(path: Path): MountStatus {
    val descriptor = descriptorOrNull(path) ?: return MountStatus.Unmounted
    return if (sessions.isConnected(descriptor)) MountStatus.Mounted else MountStatus.Unmounted
  }

  /**
   * Deploys IJent in the container of [path]. A stopped container of the last [getRoots] starts first.
   * When the user cancels the progress, the function returns, and the next
   * [getRoots] shows the container as a virtual root. The function removes the mount failure of the root at its start,
   * and it keeps a new failure for the next [getRoots].
   *
   * @throws EelUnavailableException when the start or the deployment fails. The chooser shows the message on a real root.
   */
  override suspend fun mount(path: Path) {
    val descriptor = descriptorOrNull(path) ?: return
    mountContainer(descriptor, knownName(descriptor.rootPathString) ?: descriptor.containerId)
  }

  /**
   * Runs [startAndConnect] in the [progress] of the container [name]. It replaces the kept failure of the root with the new failure, if any.
   *
   * @return true on success, and false when the user cancels the progress.
   * @throws EelUnavailableException when the start or the deployment fails.
   */
  private suspend fun mountContainer(descriptor: ContainerEelDescriptor, name: @NlsSafe String): Boolean {
    val rootId = descriptor.rootPathString
    mountFailures.remove(rootId)
    try {
      val isCompleted = progress.run(name) { startAndConnect(descriptor) }
      if (!isCompleted) {
        LOG.info("The user cancelled the deployment in the container root $rootId")
      }
      return isCompleted
    }
    catch (e: ContainerEelUnavailableException) {
      mountFailures[rootId] = e.failure
      throw e
    }
    catch (e: EelUnavailableException) {
      mountFailures[rootId] = ContainerFailure(ContainerEngineEelBundle.message("container.summary.unknown"), e.localizedMessage ?: e.message)
      throw e
    }
  }

  /**
   * For the root of an engine that cannot list, drops the kept failure of its tool default and returns null. This is an explicit retry.
   * Else it starts a stopped container of the last [getRoots] and deploys IJent in it.
   * Returns null when the start or the deployment fails or the user cancels the progress. Only a failure leaves a message, see [getRoots].
   */
  override suspend fun mountVirtualRoot(virtualRoot: Root): Path? {
    if (virtualRoot.id.startsWith(ENGINE_ROOT_ID_PREFIX)) {
      environment.retryToolDefault(EngineProviderId(virtualRoot.id.removePrefix(ENGINE_ROOT_ID_PREFIX)))
      return null
    }
    val descriptor = ContainerEelRoots.descriptorOfPath(virtualRoot.id) ?: return null
    try {
      if (!mountContainer(descriptor, virtualRoot.presentation.presentableName)) return null
    }
    catch (e: EelUnavailableException) {
      LOG.warn("Cannot open the container root ${virtualRoot.id}", e)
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
    if (state.get().stopped.any { it.rootId == descriptor.rootPathString }) {
      val failure = changeState(descriptor.rootPathString, StateChange.START)
      if (failure != null) {
        throw ContainerEelUnavailableException(ContainerEelUnavailableException.Reason.FAILURE, failure, null)
      }
    }
    sessions.connect(descriptor)
  }

  override fun getFileWatcherAdapter(): FileWatcherAdapter = EelFileWatcherAdapter()

  override fun getCustomLoadingText(): @Nls String = ContainerEngineEelBundle.message("file.chooser.loading")

  /**
   * The text tells that the last [getRoots] found no engine with a CLI, that the user hid each engine, or that no container exists.
   */
  override fun getNoEntriesText(): @Nls String {
    val statuses = state.get().statuses
    return when {
      statuses.isEmpty() -> ContainerEngineEelBundle.message("file.chooser.no.engines")
      statuses.all { it.isHidden } -> ContainerEngineEelBundle.message("file.chooser.all.engines.hidden")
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

    val key: EngineConnectionKey get() = checkNotNull(descriptor.connectionKey)
  }

  /**
   * The containers of [engine] in one listing, or the reason of a failed listing.
   * A hidden engine has no container and no failure.
   */
  private class ConnectionListing(
    val engine: LocalEngine,
    val containers: List<ListedContainer>,
    val failure: ContainerFailure?,
    val isHidden: Boolean = false,
  ) {
    val connection: EngineConnection get() = engine.connection

    val running: List<ListedContainer> = containers.filter { it.isRunning }

    val stopped: List<ListedContainer> = containers.filterNot { it.isRunning }

    val status: ContainerConnectionStatus
      get() = ContainerConnectionStatus(
        providerId = connection.providerId,
        connectionKey = engine.key,
        connectionName = connection.name,
        runningContainers = running.size,
        failure = failure,
        stoppedContainers = stopped.size,
        engineName = engine.provider.displayName,
        context = engine.context,
        isHidden = isHidden,
      )

    /** Returns the root of a failed listing, or null when the listing did not fail. A hidden engine has no failure. */
    fun toFailedRoot(): Root? {
      val cause = failure ?: return null
      val context = engine.context?.takeIf { it.isNotBlank() }
      return Root(
        id = ENGINE_ROOT_ID_PREFIX + engine.provider.id.value,
        presentation = Presentation(
          presentableName = engine.provider.displayName,
          icon = AllIcons.General.Warning,
          comment = if (context == null) cause.summary else rootComment(context, cause.summary),
        ),
      )
    }
  }

  /**
   * Returns the containers of [engine] in each state. A failure gives no container, the reason of the failure and a log line.
   * A hidden engine gets no engine call.
   */
  private suspend fun listContainers(engine: LocalEngine, isHidden: Boolean): ConnectionListing {
    val connection = engine.connection
    if (isHidden) return ConnectionListing(engine, emptyList(), null, isHidden = true)
    engine.failure?.let { return failed(engine, it) }
    val provider = environment.findProvider(connection.providerId)
    if (provider == null) {
      LOG.debug { "The IDE has no provider ${connection.providerId} for the engine ${engine.key}" }
      val headline = ContainerEngineEelBundle.message("container.provider.not.found", connection.providerId.value)
      return failed(engine, ContainerFailure(summaryOf(ContainerEelUnavailableException.Reason.PROVIDER_NOT_FOUND), headline))
    }
    val result = try {
      // The outer limit is a backstop. The launcher ends the process at listTimeout.
      withContext(EngineCliTimeout(listTimeout)) {
        withTimeoutOrNull(listTimeout + CLI_TIMEOUT_MARGIN) {
          when (val operations = provider.operations(connection)) {
            is EngineResult.Success -> operations.value.list()
            EngineResult.Unsupported -> EngineResult.Unsupported
            is EngineResult.MissingPrerequisite -> operations
            EngineResult.MissingContainer -> EngineResult.MissingContainer
            is EngineResult.Failure -> operations
          }
        }
      }
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      LOG.warn("Cannot list the containers of the engine ${engine.key}", e)
      val headline = ContainerEngineEelBundle.message("container.list.failed")
      val summary = summaryOf(ContainerEelUnavailableException.Reason.FAILURE)
      return failed(engine, ContainerFailure(summary, headline, listOfNotNull(e.message)))
    }
    if (result == null) {
      LOG.warn("The engine ${engine.key} did not list its containers in $listTimeout")
      val seconds = listTimeout.inWholeSeconds.coerceAtLeast(1).toString()
      val headline = ContainerEngineEelBundle.message("container.list.timeout", seconds)
      return failed(engine, ContainerFailure(ContainerEngineEelBundle.message("container.summary.no.answer"), headline))
    }
    val failure = when (result) {
      is EngineResult.Success -> return ConnectionListing(engine, result.value.mapNotNull { snapshot -> listed(engine, snapshot) }, null)
      EngineResult.Unsupported -> ContainerFailure(
        summaryOf(ContainerEelUnavailableException.Reason.UNSUPPORTED),
        ContainerEngineEelBundle.message("container.list.unsupported"),
      )
      is EngineResult.MissingPrerequisite -> result.toContainerFailure()
      // The list operation names no container, so the engine must not give this result.
      EngineResult.MissingContainer -> ContainerFailure(
        summaryOf(ContainerEelUnavailableException.Reason.FAILURE),
        ContainerEngineEelBundle.message("container.list.failed"),
      )
      is EngineResult.Failure -> result.toContainerFailure(engine.provider.displayName)
    }
    LOG.debug { "Cannot list the containers of the engine ${engine.key}: ${describe(result)}" }
    return failed(engine, failure)
  }

  private fun failed(engine: LocalEngine, failure: ContainerFailure): ConnectionListing =
    ConnectionListing(engine, emptyList(), failure)

  private fun listed(engine: LocalEngine, snapshot: ContainerSnapshot): ListedContainer? {
    val descriptor = ContainerEelRoots.descriptorOf(engine.connection.providerId, snapshot.ref.nativeKey, engine.key) ?: return null
    return ListedContainer(engine.connection, snapshot, descriptor)
  }

  /**
   * A stopped container is always a virtual root. The comment has the engine name, and then `Stopped`.
   * A [failure] replaces the state in the comment of each root.
   */
  private fun ListedContainer.toRoot(failure: ContainerFailure?): Root {
    val icon: Icon = if (failure != null) AllIcons.General.Error else CONTAINER_ICON
    val detail = failure?.summary ?: if (isRunning) null else ContainerEngineEelBundle.message("file.chooser.root.stopped")
    val comment = if (detail == null) connection.name else rootComment(connection.name, detail)
    return Root(
      id = rootId,
      presentation = Presentation(presentableName = name, icon = icon, comment = comment),
      path = if (isRunning && sessions.isConnected(descriptor)) Path.of(rootId) else null,
    )
  }

  private companion object {
    private val LOG = logger<ContainerFileChooserTab>()

    /** The ID of the root of an engine that cannot list. The provider ID follows it. The ID is no container path. */
    private const val ENGINE_ROOT_ID_PREFIX = "container-engine:"

    /** The order of the roots: by the container name, and then by the engine name. Both comparisons ignore the case. */
    private val CONTAINER_ORDER: Comparator<ListedContainer> =
      compareBy<ListedContainer, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.connection.name }

    /** Returns the grey text with [first] and [second], with a middle dot between them. */
    private fun rootComment(first: @NlsSafe String, second: @Nls String): @Nls String =
      ContainerEngineEelBundle.message("file.chooser.root.comment", first, second)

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


/** The time that an outer limit of a CLI call waits after the limit of the launcher. The launcher then reports the call. */
internal val CLI_TIMEOUT_MARGIN: Duration = 1.seconds
