// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.changes.ui

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.FilePath
import com.intellij.openapi.vcs.ex.ExclusionState
import com.intellij.openapi.vcs.ex.LineStatusTracker
import com.intellij.openapi.vcs.ex.PartialLocalLineStatusTracker
import com.intellij.openapi.vcs.impl.LineStatusTrackerManager
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.containers.CollectionFactory
import com.intellij.util.containers.HashingStrategy
import com.intellij.util.ui.update.DebouncedUpdates
import com.intellij.util.ui.update.UpdateQueue
import com.intellij.vcsUtil.VcsUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import java.util.Collections
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlin.time.Duration.Companion.milliseconds

@ApiStatus.Internal
abstract class PartiallyExcludedFilesStateHolder<T>(
  private val project: Project,
  private val hashingStrategy: HashingStrategy<T>,
) : Disposable {
  private fun PartialLocalLineStatusTracker.setExcludedFromCommit(element: T, isExcluded: Boolean) {
    getChangeListId(element)?.let { setExcludedFromCommit(it, isExcluded) }
  }

  private fun PartialLocalLineStatusTracker.getExcludedFromCommitState(element: T): ExclusionState {
    return getChangeListId(element)?.let { getExcludedFromCommitState(it) } ?: ExclusionState.NO_CHANGES
  }

  protected val updateQueue: UpdateQueue<Unit> =
    DebouncedUpdates.forScope<Unit>(
      project.service<PartiallyExcludedFilesStateHolderScopeService>().coroutineScope,
      "PartiallyExcludedFilesStateHolder",
      300.milliseconds
    )
    .runLatest {
      withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
        updateExclusionStates()
      }
    }
    .cancelOnDispose(this)

  private val lock = ReentrantReadWriteLock()
  private val includedElements = createElementsSet()
  private val trackerExclusionStates = CollectionFactory.createCustomHashingStrategyMap<T, ExclusionState>(hashingStrategy)

  /**
   * Cached result of [getIncludedSet]. The inclusion is queried once per rendered tree node (via
   * [com.intellij.openapi.vcs.changes.ui.ChangesTree.getNodeStatus]), so rebuilding the whole set on every call is
   * O(nodes * changes) and freezes the UI on large change sets - dramatically so under screen-reader accessibility
   * traversal, which re-renders every node (IJPL-249904). Guarded by [lock]; invalidated on every mutation below.
   */
  private var includedSetCache: Set<T>? = null

  init {
    MyTrackerManagerListener().install(project)
  }

  private fun createElementsSet(elements: Collection<T> = emptyList()): MutableSet<T> {
    return CollectionFactory.createCustomHashingStrategySet(hashingStrategy).also { it.addAll(elements) }
  }

  override fun dispose() {
  }

  protected abstract val trackableElements: Sequence<T>
  protected abstract fun getChangeListId(element: T): String?
  protected abstract fun findElementFor(tracker: PartialLocalLineStatusTracker, changeListId: String): T?
  protected abstract fun getFilePath(element: T): FilePath?
  protected abstract fun fireInclusionChanged()

  private fun getPartialTrackersByPath(): Map<FilePath, PartialLocalLineStatusTracker> =
    LineStatusTrackerManager.getInstanceImpl(project).getTrackers()
      .filterIsInstance<PartialLocalLineStatusTracker>()
      .associateBy { VcsUtil.getFilePath(it.virtualFile) }

  private val trackers: Sequence<Pair<T, PartialLocalLineStatusTracker>>
    get() {
      val trackersByPath = getPartialTrackersByPath()
      if (trackersByPath.isEmpty()) return emptySequence()
      return trackableElements.mapNotNull { element ->
        getFilePath(element)?.let(trackersByPath::get)?.let { tracker -> element to tracker }
      }
    }

  private fun scheduleExclusionStatesUpdate() {
    updateQueue.queue(Unit)
  }

  private inner class MyTrackerListener : PartialLocalLineStatusTracker.ListenerAdapter() {
    override fun onExcludedFromCommitChange(tracker: PartialLocalLineStatusTracker) = scheduleExclusionStatesUpdate()
    override fun onChangeListMarkerChange(tracker: PartialLocalLineStatusTracker) = scheduleExclusionStatesUpdate()
  }

  private inner class MyTrackerManagerListener : LineStatusTrackerManager.ListenerAdapter() {
    private val trackerListener = MyTrackerListener()
    private val disposable get() = this@PartiallyExcludedFilesStateHolder

    @RequiresEdt
    fun install(project: Project) {
      with(LineStatusTrackerManager.getInstanceImpl(project)) {
        addTrackerListener(this@MyTrackerManagerListener, disposable)
        getTrackers().filterIsInstance<PartialLocalLineStatusTracker>().forEach { it.addListener(trackerListener, disposable) }
      }
    }

    @RequiresEdt
    override fun onTrackerAdded(tracker: LineStatusTracker<*>) {
      if (tracker !is PartialLocalLineStatusTracker) return

      tracker.getAffectedChangeListsIds().forEach { changeListId ->
        findElementFor(tracker, changeListId)?.let { element -> tracker.setExcludedFromCommit(element, element !in includedElements) }
      }
      tracker.addListener(trackerListener, disposable)
    }

    @RequiresEdt
    override fun onTrackerRemoved(tracker: LineStatusTracker<*>) {
      if (tracker !is PartialLocalLineStatusTracker) return

      for (changeListId in tracker.getAffectedChangeListsIds()) {
        val element = findElementFor(tracker, changeListId) ?: continue

        val exclusionState = tracker.getExcludedFromCommitState(element)

        lock.write {
          trackerExclusionStates -= element
          if (exclusionState != ExclusionState.NO_CHANGES) {
            if (exclusionState != ExclusionState.ALL_EXCLUDED) {
              includedElements += element
            }
            else {
              includedElements -= element
            }
          }
          includedSetCache = null
        }
      }

      scheduleExclusionStatesUpdate()
    }
  }

  fun getIncludedSet(): Set<T> {
    lock.read {
      includedSetCache?.let { return it }
    }
    lock.write {
      // Double-checked under the write lock: another thread may have populated the cache between the two locks.
      includedSetCache?.let { return it }
      val set: MutableSet<T> = createElementsSet(includedElements)
      trackerExclusionStates.forEach { (element, state) ->
        if (state == ExclusionState.ALL_EXCLUDED) set -= element else set += element
      }
      return Collections.unmodifiableSet(set).also { includedSetCache = it }
    }
  }

  fun getExclusionState(element: T): ExclusionState {
    lock.read {
      val trackerState = trackerExclusionStates[element]
      if (trackerState != null) return trackerState
      val isIncluded = element in includedElements
      return if (isIncluded) ExclusionState.ALL_INCLUDED else ExclusionState.ALL_EXCLUDED
    }
  }

  @RequiresEdt
  fun updateExclusionStates() {
    val newTrackerStates = computeTrackerExclusionStates()

    lock.write {
      trackerExclusionStates.clear()
      trackerExclusionStates.putAll(newTrackerStates)
      includedSetCache = null
    }

    fireInclusionChanged()
  }

  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  private fun computeTrackerExclusionStates(): Map<T, ExclusionState> {
    val result = CollectionFactory.createCustomHashingStrategyMap<T, ExclusionState>(hashingStrategy)
    trackers.forEach { (element, tracker) ->
      val state = tracker.getExcludedFromCommitState(element)
      if (state != ExclusionState.NO_CHANGES) result[element] = state
    }
    return result
  }

  @RequiresEdt
  fun setIncludedElements(elements: Collection<T>) {
    val set: MutableSet<T> = createElementsSet(elements)
    trackers.forEach { (element, tracker) ->
      tracker.setExcludedFromCommit(element, element !in set)
    }

    val newTrackerStates = computeTrackerExclusionStates()

    lock.write {
      includedElements.clear()
      includedElements += elements
      trackerExclusionStates.clear()
      trackerExclusionStates.putAll(newTrackerStates)
      includedSetCache = null
    }

    fireInclusionChanged()
  }

  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  fun includeElements(elements: Collection<T>) {
    val trackersByPath = getPartialTrackersByPath()
    elements.forEach { element -> getFilePath(element)?.let(trackersByPath::get)?.setExcludedFromCommit(element, false) }

    val newTrackerStates = computeTrackerExclusionStates()

    lock.write {
      includedElements += elements
      trackerExclusionStates.clear()
      trackerExclusionStates.putAll(newTrackerStates)
      includedSetCache = null
    }

    fireInclusionChanged()
  }

  @RequiresEdt
  fun excludeElements(elements: Collection<T>) {
    val trackersByPath = getPartialTrackersByPath()
    for (element in elements) {
      getFilePath(element)?.let(trackersByPath::get)?.setExcludedFromCommit(element, true)
    }

    val newTrackerStates = computeTrackerExclusionStates()

    lock.write {
      for (element in elements) {
        includedElements.remove(element)
      }
      trackerExclusionStates.clear()
      trackerExclusionStates.putAll(newTrackerStates)
      includedSetCache = null
    }

    fireInclusionChanged()
  }

  @RequiresEdt
  fun retainElements(elements: Collection<T>) {
    val toRetain = createElementsSet(elements)

    trackers.forEach { (element, tracker) ->
      if (!toRetain.contains(element)) {
        tracker.setExcludedFromCommit(element, true)
      }
    }

    val newTrackerStates = computeTrackerExclusionStates()

    lock.write {
      includedElements.retainAll(toRetain)
      trackerExclusionStates.clear()
      trackerExclusionStates.putAll(newTrackerStates)
      includedSetCache = null
    }

    fireInclusionChanged()
  }
}

@Service(Service.Level.PROJECT)
private class PartiallyExcludedFilesStateHolderScopeService(
  val coroutineScope: CoroutineScope
)
