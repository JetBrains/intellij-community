// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vcs.changes.ui.PartiallyExcludedFilesStateHolder
import com.intellij.openapi.vcs.ex.ExclusionState
import com.intellij.openapi.vcs.ex.PartialLocalLineStatusTracker
import com.intellij.openapi.vcs.ex.RangeExclusionState
import com.intellij.openapi.vcs.impl.PartialChangesUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.util.containers.HashingStrategy
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertEquals

/**
 * Creates a [PartiallyExcludedChangesTestFixture] for one test in the project of [projectFixture].
 * Declare it as an instance field, and declare the project fixture in the companion, with `openAfterCreation = true`.
 */
@TestOnly
fun partiallyExcludedChangesFixture(projectFixture: TestFixture<Project>): TestFixture<PartiallyExcludedChangesTestFixture> =
  changeListsFixture(projectFixture, ::PartiallyExcludedChangesTestFixture)

/**
 * A [LineStatusTrackerManagerTestFixture] with a [PartiallyExcludedFilesStateHolder] for the paths of [setHolderPaths].
 */
@TestOnly
class PartiallyExcludedChangesTestFixture(
  project: Project,
  testRootDisposable: Disposable,
  testName: String,
) : LineStatusTrackerManagerTestFixture(project, testRootDisposable, testName) {
  private lateinit var stateHolder: MyStateHolder

  override fun setUp() {
    super.setUp()
    stateHolder = MyStateHolder()
    stateHolder.updateExclusionStates()
  }

  inner class MyStateHolder : PartiallyExcludedFilesStateHolder<FilePath>(project, HashingStrategy.canonical()) {
    val paths = HashSet<FilePath>()

    init {
      Disposer.register(testRootDisposable, this)
    }

    override val trackableElements: Sequence<FilePath> get() = paths.asSequence()

    override fun getChangeListId(element: FilePath): String = DEFAULT.asListNameToId()

    override fun findElementFor(tracker: PartialLocalLineStatusTracker, changeListId: String): FilePath? {
      return paths.find { it.virtualFile == tracker.virtualFile }
    }

    override fun findTrackerFor(element: FilePath): PartialLocalLineStatusTracker? {
      val file = element.virtualFile ?: return null
      return PartialChangesUtil.getPartialTracker(project, file)
    }

    override fun fireInclusionChanged() = Unit

    fun toggleElements(elements: Collection<FilePath>) {
      val hasExcluded = elements.any { getExclusionState(it) != ExclusionState.ALL_INCLUDED }
      if (hasExcluded) includeElements(elements) else excludeElements(elements)
    }

    fun waitExclusionStateUpdate() {
      // Drain any pending EDT events first so async listeners
      // have a chance to enqueue an update before we observe isAllExecuted
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      PlatformTestUtil.waitWithEventsDispatching(
        "Timed out waiting for exclusion state update",
        { updateQueue.isAllExecuted },
        10
      )
    }
  }


  fun setHolderPaths(vararg paths: String) {
    stateHolder.paths.clear()
    stateHolder.paths.addAll(paths.toFilePaths())
  }

  fun waitExclusionStateUpdate() {
    stateHolder.waitExclusionStateUpdate()
  }

  fun toggle(vararg paths: String) {
    assertThat(stateHolder.paths).containsAll(paths.toFilePaths())
    stateHolder.toggleElements(paths.toFilePaths())
  }

  fun include(vararg paths: String) {
    assertThat(stateHolder.paths).containsAll(paths.toFilePaths())
    stateHolder.includeElements(paths.toFilePaths())
  }

  fun exclude(vararg paths: String) {
    assertThat(stateHolder.paths).containsAll(paths.toFilePaths())
    stateHolder.excludeElements(paths.toFilePaths())
  }

  fun assertIncluded(vararg paths: String) {
    val expected = paths.toFilePaths().toSet()
    val actual = stateHolder.getIncludedSet()
    assertThat(actual.map { it.name }).containsExactlyInAnyOrderElementsOf(expected.map { it.name })
    assertThat(actual).containsExactlyInAnyOrderElementsOf(expected)
  }

  fun getIncludedSet(): Set<FilePath> = stateHolder.getIncludedSet()

  fun PartialLocalLineStatusTracker.assertExcluded(index: Int, expected: Boolean) {
    val range = this.getRanges()!![index]
    assertEquals(expected, range.exclusionState == RangeExclusionState.Excluded)
  }

  fun String.assertExcludedState(holderState: ExclusionState, trackerState: ExclusionState = holderState) {
    val actual = stateHolder.getExclusionState(this.toFilePath)
    assertEquals(holderState, actual)

    (toFilePath.virtualFile?.tracker as? PartialLocalLineStatusTracker)?.assertExcludedState(trackerState, DEFAULT)
  }

  fun PartialLocalLineStatusTracker.exclude(index: Int, isExcluded: Boolean) {
    val ranges = getRanges()!!
    this.setExcludedFromCommit(ranges[index], isExcluded)
    waitExclusionStateUpdate()
  }

  fun PartialLocalLineStatusTracker.moveTo(index: Int, changelistName: String) {
    val ranges = getRanges()!!
    this.moveToChangelist(ranges[index], changelistName.asListNameToList())
    waitExclusionStateUpdate()
  }
}