// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.vcs.log.data

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.getOrHandleException
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.trace
import com.intellij.openapi.progress.checkCanceled
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.RegistryManager
import com.intellij.openapi.vcs.telemetry.VcsBackendTelemetrySpan.LogData.BuildingOverlayData
import com.intellij.openapi.vcs.telemetry.VcsBackendTelemetrySpan.LogData.CollectingPreviousCommits
import com.intellij.openapi.vcs.telemetry.VcsBackendTelemetrySpan.LogData.CompactingCommits
import com.intellij.openapi.vcs.telemetry.VcsBackendTelemetrySpan.LogData.CompressingRefs
import com.intellij.openapi.vcs.telemetry.VcsBackendTelemetrySpan.LogData.FlushingCommitData
import com.intellij.openapi.vcs.telemetry.VcsBackendTelemetrySpan.LogData.Initializing
import com.intellij.openapi.vcs.telemetry.VcsBackendTelemetrySpan.LogData.JoiningMultiRepoCommits
import com.intellij.openapi.vcs.telemetry.VcsBackendTelemetrySpan.LogData.JoiningNewAndOldCommits
import com.intellij.openapi.vcs.telemetry.VcsBackendTelemetrySpan.LogData.LoadingFullLog
import com.intellij.openapi.vcs.telemetry.VcsBackendTelemetrySpan.LogData.PartialRefreshing
import com.intellij.openapi.vcs.telemetry.VcsBackendTelemetrySpan.LogData.ReadingAllCommits
import com.intellij.openapi.vcs.telemetry.VcsBackendTelemetrySpan.LogData.ReadingAllCommitsFromProvider
import com.intellij.openapi.vcs.telemetry.VcsBackendTelemetrySpan.LogData.ReadingAllCommitsInRoot
import com.intellij.openapi.vcs.telemetry.VcsBackendTelemetrySpan.LogData.ReadingRecentCommits
import com.intellij.openapi.vcs.telemetry.VcsBackendTelemetrySpan.LogData.ReadingRecentCommitsFromProvider
import com.intellij.openapi.vcs.telemetry.VcsBackendTelemetrySpan.LogData.ReadingRecentCommitsInRoot
import com.intellij.openapi.vcs.telemetry.VcsBackendTelemetrySpan.LogData.Refreshing
import com.intellij.openapi.vcs.telemetry.VcsBackendTelemetrySpan.LogData.StoringCommitData
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.vcs.impl.shared.telemetry.VcsTracer
import com.intellij.platform.vcs.impl.shared.telemetry.trace
import com.intellij.platform.vcs.impl.shared.telemetry.traceSuspending
import com.intellij.platform.vcs.impl.shared.telemetry.withVcsAttributes
import com.intellij.vcs.log.TimedVcsCommit
import com.intellij.vcs.log.VcsLogProvider
import com.intellij.vcs.log.VcsLogProvider.RefsLoadingPolicy
import com.intellij.vcs.log.VcsLogProviderRequirementsEx
import com.intellij.vcs.log.VcsLogRootStoredRefs
import com.intellij.vcs.log.VcsRefsContainer
import com.intellij.vcs.log.graph.GraphCommit
import com.intellij.vcs.log.graph.GraphCommitImpl
import com.intellij.vcs.log.impl.RequirementsImpl
import com.intellij.vcs.log.impl.SimpleLogProviderRequirements
import com.intellij.vcs.log.statistics.VcsLogPerformanceStatisticsCollector
import com.intellij.vcs.log.statistics.finishUpdateDataPackActivity
import it.unimi.dsi.fastutil.ints.IntOpenHashSet
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.onClosed
import kotlinx.coroutines.channels.onFailure
import kotlinx.coroutines.channels.onSuccess
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import org.jetbrains.annotations.VisibleForTesting
import java.util.function.Consumer
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.measureTimedValue

private val LOG = Logger.getInstance(VcsLogRefresherImpl::class.java)

@ApiStatus.Internal
class VcsLogRefresherImpl(
  parentCs: CoroutineScope,
  private val project: Project,
  private val storage: VcsLogStorage,
  private val providers: Map<VirtualFile, VcsLogProvider>,
  private val progress: VcsLogProgress,
  private val commitDataConsumer: VcsLogCommitDataConsumer?,
  private val dataPackUpdateHandler: Consumer<VcsLogGraphData>,
  private val recentCommitCount: Int,
) : VcsLogRefresher {
  private val refreshRequests = Channel<RefreshRequest>(Channel.UNLIMITED)
  private val refresherJob: Job

  @Volatile
  override var currentDataPack: VcsLogGraphData = VcsLogGraphData.Empty
    private set(value) {
      field = value
      if (value.isFull) isReleased = false
      LOG.debug("New data pack received: $value")
      dataPackUpdateHandler.accept(value)
    }

  /**
   * Whether the current data pack was released by [release] and was not reloaded yet.
   */
  @Volatile
  var isReleased: Boolean = false
    private set

  private val _isBusy = MutableStateFlow(false)
  val isBusy = _isBusy.asStateFlow()

  init {
    refresherJob = parentCs.launch(Dispatchers.Default + CoroutineName("Vcs Log Refresher"), CoroutineStart.LAZY) {
      try {
        _isBusy.value = true
        currentDataPack = runInitialRefresh()
        refreshRequests.send(RefreshRequest(providers.keys, false))
        handleRefreshRequests()
      }
      finally {
        shutDown()
      }
    }
  }

  private suspend fun runInitialRefresh(): VcsLogGraphData {
    return try {
      loadFirstBlock()
    }
    catch (ce: CancellationException) {
      throw ce
    }
    catch (e: Exception) {
      LOG.info("Failed to load initial data", e)
      VcsLogGraphData.Error(e)
    }
  }

  /**
   * Continuously handles incoming refresh requests for updating the VCS log data pack.
   * The method runs indefinitely, unless [refresherJob] is interrupted.
   *
   * If a series of refresh requests is received, they are accumulated and processed in a batch.
   * Moreover, if a new request is received while processing a batch, no data pack update is performed until
   * it is processed.
   */
  private suspend fun handleRefreshRequests(): Nothing {
    while (true) {
      checkCanceled()
      val request = checkWasRequested() ?: refreshRequests.receive()
      val requests = mutableListOf(request)
      runCatching {
        progress.runWithProgress(VcsLogData.DATA_PACK_REFRESH) {
          var dataPack = currentDataPack
          val refreshSessionData = RefreshSessionData()
          while (true) {
            checkCanceled()
            val cumulativeRequest = accumulateRequests(requests) ?: break
            LOG.debug("Cumulative refresh request: $cumulativeRequest")
            dataPack = handleRequest(dataPack, refreshSessionData, cumulativeRequest)
          }
          if (dataPack !== currentDataPack) {
            currentDataPack = dataPack
          }
        }
      }.getOrHandleException { e ->
        LOG.warn("Failed to handle the VCS Log refresh requests", e)
      }
    }
  }

  private fun accumulateRequests(accumulator: MutableList<RefreshRequest>): RefreshRequest? {
    refreshRequests.receiveAll(accumulator::add)
    if (accumulator.isEmpty()) {
      LOG.trace("No refresh requests received")
      return null
    }

    LOG.debug("Refresh requests: $accumulator")
    val cumulativeRequest = RefreshRequest.fold(accumulator)
    accumulator.clear()
    return cumulativeRequest
  }

  private suspend fun handleRequest(
    currentDataPack: VcsLogGraphData,
    refreshSessionData: RefreshSessionData,
    request: RefreshRequest,
  ): VcsLogGraphData {
    val rootsToRefresh = request.roots
    if (rootsToRefresh.isEmpty()) {
      LOG.debug("No roots to refresh")
      return currentDataPack
    }

    LOG.debug("Refreshing roots: ${request.roots}")
    val loadOverlayData = request.loadOverlayData && VcsLogGraphData.OverlayData.isEnabled
    // the recent log of all roots contains the overlay commits, so the small datapack is not necessary
    val overlayFromRecentLog = loadOverlayData && currentDataPack.isFull && rootsToRefresh.containsAll(providers.keys) &&
                               RegistryManager.getInstanceAsync().`is`("vcs.log.small.data.pack.from.recent.commits")
    if (loadOverlayData && !overlayFromRecentLog) {
      val smallDataPack = loadSmallDataPack()
      if (smallDataPack !== VcsLogGraphData.Empty) {
        dataPackUpdateHandler.accept(smallDataPack)
      }
    }

    checkCanceled()
    return runCatching {
      val partiallyLoadedLog =
        if (currentDataPack.isFull) loadUpdatedDataPack(currentDataPack, refreshSessionData, rootsToRefresh, overlayFromRecentLog)
        else null

      partiallyLoadedLog ?: loadFullLog()
    }.recoverCatching { e ->
      rethrowControlFlowException(e)
      VcsLogGraphData.Error(e)
    }.getOrThrow()
  }

  override fun initialize() {
    refresherJob.start()
  }

  /**
   * Synchronously checks if a request was submitted and resets the busy state if there are none.
   *
   * @return true if a request was submitted, false if not.
   */
  @Synchronized
  private fun checkWasRequested(): RefreshRequest? {
    val request = refreshRequests.tryReceive().getOrNull()
    if (request == null) {
      _isBusy.value = false
    }
    return request
  }

  @Synchronized
  override fun refresh(rootsToRefresh: Collection<VirtualFile>, optimized: Boolean) {
    if (rootsToRefresh.isEmpty()) return

    refresherJob.start()
    refreshRequests.trySend(RefreshRequest(rootsToRefresh.toSet(), optimized)).onSuccess {
      _isBusy.value = true
    }.onClosed {
      LOG.warn("Log refresher is already shut down. Refresh will not be performed", it)
    }.onFailure {
      LOG.error("Failed to send a VCS log refresh request", it)
    }
  }

  /**
   * Drops the current data pack to free the memory of the permanent graph.
   * The next refresh, or [PostponableLogRefresher][com.intellij.vcs.log.impl.PostponableLogRefresher] on a log UI activation,
   * loads the full log again.
   *
   * Does nothing when a refresh is queued or runs, or when the current data pack is not full.
   */
  @Synchronized
  fun release() {
    if (_isBusy.value) return
    if (!currentDataPack.isFull) return
    LOG.debug("Releasing the data pack")
    isReleased = true
    currentDataPack = VcsLogGraphData.Empty
  }

  @Synchronized
  private fun shutDown() {
    refreshRequests.close()
    _isBusy.value = false
  }

  @TestOnly
  suspend fun awaitNotBusy() {
    _isBusy.first { !it }
  }

  private suspend fun loadFirstBlock(): VcsLogGraphData =
    VcsTracer.traceSuspending(Initializing) {
      LOG.debug("Loading the first block")
      val commitCountRequirements = SimpleLogProviderRequirements(recentCommitCount)
      val data = loadRecentData(providers.keys.associateWith { commitCountRequirements })
      checkCanceled()
      val compoundList = multiRepoJoin(data.commits).take(recentCommitCount)
      checkCanceled()
      VcsLogGraphDataFactory.buildData(compoundList, data.refs, providers, storage, false)
    }

  private suspend fun loadUpdatedDataPack(
    dataPack: VcsLogGraphData,
    refreshSessionData: RefreshSessionData,
    roots: Collection<VirtualFile>,
    overlayFromRecentLog: Boolean,
  ): VcsLogGraphData? =
    VcsTracer.traceSuspending(Refreshing) {
      LOG.debug("Loading the recent data for roots $roots")
      val permanentGraph = dataPack.permanentGraph
      val currentRefs = dataPack.refsModel.refsByRoot
      val previousLog by lazy(LazyThreadSafetyMode.NONE) {
        VcsTracer.trace(CollectingPreviousCommits) { span ->
          permanentGraph.allCommits.toList().also { span.setAttribute("commitCount", it.size.toLong()) }
        }
      }
      var commitCount = recentCommitCount
      repeat(2) { attempt ->
        val activity = providers.values.singleOrNull()?.let { singleProvider ->
          VcsLogPerformanceStatisticsCollector.startUpdateDataPackActivity(project, singleProvider.supportedVcs)
        }
        val (currentAttemptData, loadTime) = measureTimedValue {
          loadRecentData(prepareRequirements(roots, commitCount, currentRefs))
        }
        checkCanceled()
        refreshSessionData.put(currentAttemptData)
        val compoundLog = multiRepoJoin(refreshSessionData.commits)
        if (overlayFromRecentLog && attempt == 0) showOverlayData(compoundLog, refreshSessionData.refs)
        val allNewRefs = currentRefs.toMutableMap().apply {
          replaceAll { root, refs ->
            refreshSessionData.getRefs(root) ?: refs
          }
        }
        checkCanceled()
        val (joinedFullLog, joinTime) = measureTimedValue {
          join(previousLog, compoundLog, currentRefs, allNewRefs)
        }
        if (joinedFullLog != null) {
          val (result, buildTime) = measureTimedValue {
            VcsLogGraphDataFactory.buildData(joinedFullLog, allNewRefs, providers, storage, true)
          }
          activity?.finishUpdateDataPackActivity(loadTime, joinTime, buildTime, result)
          return@traceSuspending result
        }
        commitCount *= 5
      }
      // couldn't join => need to reload everything; if 5000 commits is still not enough, it's worth reporting:
      LOG.info("Couldn't join ${commitCount / 5} recent commits to the log (${permanentGraph.allCommits.size} commits)")
      return@traceSuspending null
    }

  private suspend fun loadFullLog(): VcsLogGraphData =
    VcsTracer.traceSuspending(LoadingFullLog) {
      LOG.debug("Loading the full log")
      val logInfo = readFullLogFromVcs()
      checkCanceled()
      val graphCommits = multiRepoJoin(logInfo.commits)
      checkCanceled()
      VcsLogGraphDataFactory.buildData(graphCommits, logInfo.refs, providers, storage, true)
    }

  private suspend fun loadSmallDataPack(): VcsLogGraphData =
    VcsTracer.traceSuspending(PartialRefreshing) {
      val commitCount = VcsLogGraphData.OverlayData.commitsCount
      LOG.debug("Loading a small datapack for $commitCount commits")
      try {
        val requirements = prepareRequirements(providers.keys, commitCount, null)
        val data = loadRecentData(requirements)
        val compoundList = multiRepoJoin(data.commits).take(commitCount)
        return@traceSuspending VcsLogGraphDataFactory.buildOverlayData(compoundList, data.refs, providers, storage)
      }
      catch (ce: CancellationException) {
        throw ce
      }
      catch (e: Exception) {
        LOG.info(e)
      }
      VcsLogGraphData.Empty
    }

  /**
   * Builds the overlay data from the first commits of [log] and [refs], and passes it to [dataPackUpdateHandler].
   * It replaces [loadSmallDataPack] when [log] is the joined recent commits of all roots.
   */
  private fun showOverlayData(log: List<GraphCommit<Int>>, refs: Map<VirtualFile, VcsLogRootStoredRefs>) {
    try {
      val overlayData = VcsTracer.trace(BuildingOverlayData) {
        val commits = log.take(VcsLogGraphData.OverlayData.commitsCount)
        VcsLogGraphDataFactory.buildOverlayData(commits, refs, providers, storage)
      }
      dataPackUpdateHandler.accept(overlayData)
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      LOG.info(e)
    }
  }

  private fun prepareRequirements(roots: Collection<VirtualFile>, commitCount: Int, prevRefs: Map<VirtualFile, VcsLogRootStoredRefs>?) =
    roots.associateWith { root ->
      val refs = prevRefs?.get(root)
      if (refs == null) {
        RequirementsImpl(commitCount, true, EmptyRefs, false)
      }
      else {
        RequirementsImpl(commitCount, true, refs)
      }
    }

  private suspend fun loadRecentData(requirements: Map<VirtualFile, VcsLogProvider.Requirements>): RefreshSessionData =
    VcsTracer.traceSuspending(ReadingRecentCommits) {
      LOG.debug("Loading the recent data by requirements $requirements")
      val refreshSessionData = RefreshSessionData()
      for ((root, requirements) in requirements) {
        LOG.trace { "Loading recent data for root $root with requirements $requirements" }
        val provider = requireNotNull(providers[root]) { "Cannot find provider for root $root" }
        VcsTracer.traceSuspending(ReadingRecentCommitsInRoot) {
          it.withVcsAttributes(root)
          val data = VcsTracer.traceSuspending(ReadingRecentCommitsFromProvider) {
            provider.readRecentCommits(root, requirements, requirements.toRefsLoadingPolicy())
          }
          checkCanceled()
          val commits = VcsTracer.traceSuspending(CompactingCommits) {
            data.commits.map {
              compactCommit(it, root)
            }
          }
          checkCanceled()
          val compressedRefs = VcsTracer.trace(CompressingRefs) { RootRefsModel.create(data.refsIterable, storage) }
          refreshSessionData.put(root, commits, compressedRefs)

          val users = buildSet {
            for (metadata in data.commits) {
              add(metadata.author)
              add(metadata.committer)
            }
          }
          VcsTracer.trace(StoringCommitData) { span ->
            span.setAttribute("commitCount", commits.size.toLong())
            span.setAttribute("userCount", users.size.toLong())
            commitDataConsumer?.storeData(root, commits, users)
            commitDataConsumer?.storeRecentDetails(data.commits)
          }
        }
      }
      VcsTracer.traceSuspending(FlushingCommitData) { commitDataConsumer?.onAllDataLoaded(onFullReload = false) }
      refreshSessionData
    }

  private suspend fun readFullLogFromVcs(): RefreshSessionData =
    VcsTracer.traceSuspending(ReadingAllCommits) {
      val refreshSessionData = RefreshSessionData()
      for ((root, provider) in providers.entries) {
        LOG.trace("Loading the full data for root $root")
        VcsTracer.traceSuspending(ReadingAllCommitsInRoot) { span ->
          span.withVcsAttributes(root)
          val graphCommits = mutableListOf<GraphCommit<Int>>()
          val data = VcsTracer.traceSuspending(ReadingAllCommitsFromProvider) {
            withContext(Dispatchers.IO) {
              coroutineToIndicator {
                provider.readAllHashes(root) {
                  graphCommits.add(compactCommit(it, root))
                }
              }
            }
          }
          val compressedRefs = VcsTracer.trace(CompressingRefs) { RootRefsModel.create(data.refs, storage) }
          refreshSessionData.put(root, graphCommits, compressedRefs)

          VcsTracer.trace(StoringCommitData) { storeSpan ->
            storeSpan.setAttribute("commitCount", graphCommits.size.toLong())
            storeSpan.setAttribute("userCount", data.users.size.toLong())
            commitDataConsumer?.storeData(root, graphCommits, data.users)
          }
        }
      }
      LOG.trace("Full data flushing")
      VcsTracer.traceSuspending(FlushingCommitData) { commitDataConsumer?.onAllDataLoaded(onFullReload = true) }
      refreshSessionData
    }

  private fun compactCommit(commit: TimedVcsCommit, root: VirtualFile): GraphCommit<Int> {
    val commitIdx = storage.getCommitIndex(commit.getId(), root)
    val parents = commit.getParents().map { storage.getCommitIndex(it, root) }
    return GraphCommitImpl.createIntCommit(commitIdx, parents, commit.getTimestamp())
  }

  private suspend fun join(
    fullLog: List<GraphCommit<Int>>,
    recentCommits: List<GraphCommit<Int>>,
    previousRefs: Map<VirtualFile, VcsLogRootStoredRefs>,
    newRefs: Map<VirtualFile, VcsLogRootStoredRefs>,
  ): List<GraphCommit<Int>>? {
    if (fullLog.isEmpty()) return recentCommits

    return VcsTracer.traceSuspending(JoiningNewAndOldCommits) {
      val prevRefIndices = previousRefs.values.flatMapTo(IntOpenHashSet()) { it.getRefsIndexes() }
      val newRefIndices = newRefs.values.flatMapTo(IntOpenHashSet()) { it.getRefsIndexes() }

      try {
        VcsLogJoiner<Int, GraphCommit<Int>>().addCommits(fullLog, prevRefIndices, recentCommits, newRefIndices).first
      }
      catch (e: VcsLogRefreshNotEnoughDataException) {
        // valid case: e.g. another developer merged a long-developed branch, or we just didn't pull for a long time
        LOG.info(e)
        null
      }
      catch (e: IllegalStateException) {
        // it happens from time to time, but we don't know why, and can hardly debug it.
        LOG.info(e)
        null
      }
    }
  }

  private suspend fun <T : GraphCommit<Int>> multiRepoJoin(commits: Collection<List<T>>): List<T> =
    VcsTracer.traceSuspending(JoiningMultiRepoCommits) {
      VcsLogMultiRepoJoiner<Int, T>().join(commits)
    }
}

private data class RefreshRequest(
  val roots: Set<VirtualFile>,
  /**
   * @see [VcsLogGraphData.OverlayData]
   */
  val loadOverlayData: Boolean,
) {
  companion object {
    fun fold(requests: List<RefreshRequest>): RefreshRequest {
      val roots = mutableSetOf<VirtualFile>()
      var loadOverlayData = false
      requests.forEach { request ->
        roots.addAll(request.roots)
        loadOverlayData = loadOverlayData || request.loadOverlayData
      }
      return RefreshRequest(roots, loadOverlayData)
    }
  }
}

private class RefreshSessionData {
  private val refsByRoot = HashMap<VirtualFile, VcsLogRootStoredRefs>()
  private val commitsByRoot = HashMap<VirtualFile, List<GraphCommit<Int>>>()

  fun put(other: RefreshSessionData) {
    commitsByRoot.putAll(other.commitsByRoot)
    refsByRoot.putAll(other.refsByRoot)
  }

  fun put(root: VirtualFile, commits: List<GraphCommit<Int>>, refs: VcsLogRootStoredRefs) {
    commitsByRoot[root] = commits
    refsByRoot[root] = refs
  }

  val commits: Collection<List<GraphCommit<Int>>>
    get() = commitsByRoot.values

  val refs: Map<VirtualFile, VcsLogRootStoredRefs>
    get() = refsByRoot.toMap()

  fun getRefs(root: VirtualFile): VcsLogRootStoredRefs? = refsByRoot[root]
}

/**
 * Receive all immediately available elements from the channel
 */
private inline fun <T> Channel<T>.receiveAll(consumer: (T) -> Unit) {
  var nextItem: T?
  do {
    nextItem = tryReceive().getOrNull()
    if (nextItem != null) {
      consumer(nextItem)
    }
  }
  while (nextItem != null)
}

private class LoadRefsPolicy(override val previouslyLoadedRefs: VcsRefsContainer) : RefsLoadingPolicy.LoadAllRefs

@ApiStatus.Internal
@VisibleForTesting
fun VcsLogProvider.Requirements.toRefsLoadingPolicy(): RefsLoadingPolicy =
  if (this !is VcsLogProviderRequirementsEx || !isRefreshRefs) RefsLoadingPolicy.FromLoadedCommits
  else LoadRefsPolicy(previousRefs)
