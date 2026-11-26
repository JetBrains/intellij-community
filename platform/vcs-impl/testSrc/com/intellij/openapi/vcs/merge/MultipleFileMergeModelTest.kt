// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.merge

import com.intellij.diff.merge.MergeResult
import com.intellij.diff.util.Side
import com.intellij.internal.statistic.FUCollectorTestCase
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.ui.ColumnInfo
import com.jetbrains.fus.reporting.model.lion3.LogEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
internal class MultipleFileMergeModelTest {
  private val projectFixture = projectFixture()
  private val project: Project get() = projectFixture.get()

  @Test
  fun fileThatCannotBeMergedGetsNoMergeModelAndNeverOpens(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    val mergeable = LightVirtualFile("file.txt", "text")
    val unmergeable = LightVirtualFile("submodule", "")
    val provider = TestMergeProvider(mergeable = setOf(mergeable))
    val model = MultipleFileMergeModel(project, listOf(mergeable, unmergeable), provider, MergeDialogCustomizer(), disposable)

    assertNull(model.prepareMergeModel(unmergeable))
    val filesToOpen = withContext(Dispatchers.EDT) {
      model.getFilesToOpen(listOf(unmergeable), compareBy { it.name })
    }
    assertEquals(listOf(mergeable), filesToOpen)
  }

  @Test
  fun stateFollowsTheMergeModelAndTheProcessedFiles(): Unit = timeoutRunBlocking {
    // A merge model must be disposed on the EDT, and the test disposable is not
    val disposable = Disposer.newDisposable()
    try {
      checkStateFollowsTheMergeModelAndTheProcessedFiles(disposable)
    }
    finally {
      withContext(Dispatchers.EDT) { Disposer.dispose(disposable) }
    }
  }

  @Test
  fun sideAcceptanceGivesMergeModelsOnlyToTextFilesThatCanBeMerged(): Unit = timeoutRunBlocking {
    val disposable = Disposer.newDisposable()
    try {
      val binary = LightVirtualFile("image.png", "")
      val mergeable = LightVirtualFile("file.txt", "")
      val unmergeable = LightVirtualFile("submodule", "")
      val provider = TestMergeProvider(mergeable = setOf(mergeable), binary = setOf(binary))
      val model = withContext(Dispatchers.EDT) {
        MultipleFileMergeModel(project, listOf(binary, mergeable, unmergeable), provider, MergeDialogCustomizer(), disposable)
      }

      val acceptance = model.prepareSideAcceptance(listOf(binary, mergeable, unmergeable))

      assertEquals(listOf(mergeable), acceptance.filesWithModel)
      assertEquals(listOf(binary, unmergeable), acceptance.filesWithoutModel)
    }
    finally {
      withContext(Dispatchers.EDT) { Disposer.dispose(disposable) }
    }
  }

  @Test
  fun resolveSimpleConflictsPublishesAndLogsTheResult(): Unit = timeoutRunBlocking {
    val disposable = Disposer.newDisposable()
    try {
      val file = LightVirtualFile("file.txt", "")
      val provider = TestMergeProvider(mergeable = setOf(file))
      val model = withContext(Dispatchers.EDT) {
        MultipleFileMergeModel(project, listOf(file), provider, MergeDialogCustomizer(), disposable)
      }

      val events = collectLogEvents(disposable) {
        runBlocking { model.resolveSimpleConflicts(listOf(file)) }
      }

      // The conflict of the test provider changes both sides, so it has no simple resolution
      assertEquals(AutoResolveState.Finished(resolvedChanges = 0, unresolvedChanges = 1, filesWithUnresolvedChanges = 1,
                                             canRunAgain = false),
                   model.state.value.autoResolve)
      val pressed = events.single { it.event.id == "magic.wand.pressed" }
      assertEquals("NO_EFFECT", pressed.event.data["magic_wand_result"])
      assertEquals("ITERATIVE", pressed.event.data["flow"])
      val session = events.single { it.event.id == "magic.wand.session.result" }
      assertEquals("NO_EFFECT", session.event.data["magic_wand_result"])

      val revertEvents = collectLogEvents(disposable) {
        runBlocking { withContext(Dispatchers.EDT) { model.revertResolution(listOf(file)) } }
      }
      assertEquals(AutoResolveState.Finished(resolvedChanges = 0, unresolvedChanges = 1, filesWithUnresolvedChanges = 1,
                                             canRunAgain = true),
                   model.state.value.autoResolve)
      val revert = revertEvents.single { it.event.id == "revert.used" }
      assertEquals("CONFLICTS_TABLE", revert.event.data["source_place"])
      assertEquals("UNRESOLVED", revert.event.data["revert_used_on"])
    }
    finally {
      withContext(Dispatchers.EDT) { Disposer.dispose(disposable) }
    }
  }

  @Test
  fun resolveSimpleConflictsPublishesThatTheUserDidNotReviewTheResolvedFile(): Unit = timeoutRunBlocking {
    val disposable = Disposer.newDisposable()
    try {
      val file = LightVirtualFile("file.txt", "")
      // Two changes that do not conflict, so Resolve All Simple Conflicts resolves both
      val provider =
        TestMergeProvider(mergeable = setOf(file), base = "alpha\n=\nbeta\n", yours = "ALPHA\n=\nbeta\n", theirs = "alpha\n=\nBETA\n")
      val model = withContext(Dispatchers.EDT) {
        MultipleFileMergeModel(project, listOf(file), provider, MergeDialogCustomizer(), disposable)
      }
      model.prepareMergeModel(file)!!
      // The user sees the file in the merge viewer, and closes the viewer
      withContext(Dispatchers.EDT) { model.applyViewerResult(file, MergeResult.CANCEL) }
      assertEquals(MergeChangesState(all = 2, resolved = 0, resolvedConflicts = 0, hasAutoResolvableChanges = true, isReviewed = true),
                   model.state.value[file]!!.changes)

      model.resolveSimpleConflicts(listOf(file))

      assertEquals(MergeChangesState(all = 2, resolved = 2, resolvedConflicts = 0, hasAutoResolvableChanges = false, isReviewed = false),
                   model.state.value[file]!!.changes)
    }
    finally {
      withContext(Dispatchers.EDT) { Disposer.dispose(disposable) }
    }
  }

  private suspend fun checkStateFollowsTheMergeModelAndTheProcessedFiles(disposable: Disposable) {
    val file = LightVirtualFile("file.txt", "")
    val provider = TestMergeProvider(mergeable = setOf(file))
    val model = withContext(Dispatchers.EDT) {
      MultipleFileMergeModel(project, listOf(file), provider, MergeDialogCustomizer(), disposable)
    }
    assertNull(model.state.value[file]!!.changes)

    val mergeModel = model.prepareMergeModel(file)!!
    assertEquals(MergeChangesState(all = 1, resolved = 0, resolvedConflicts = 0, hasAutoResolvableChanges = false, isReviewed = false),
                 model.state.value[file]!!.changes)

    // A change of the merge model reaches the state through its listener
    withContext(Dispatchers.EDT) { mergeModel.acceptRevisionForSide(Side.RIGHT) }
    assertEquals(1, model.state.value[file]!!.changes!!.resolved)

    withContext(Dispatchers.EDT) { model.revertResolution(listOf(file)) }
    assertNull(model.state.value[file]!!.changes)

    model.prepareMergeModel(file)!!
    withContext(Dispatchers.EDT) { model.acceptSideForModels(Side.LEFT, listOf(file)) }
    assertEquals(MergeChangesState(all = 1, resolved = 1, resolvedConflicts = 1, hasAutoResolvableChanges = false, isReviewed = true),
                 model.state.value[file]!!.changes)

    model.markFilesProcessed(listOf(file), MergeSession.Resolution.AcceptedYours)
    assertTrue(model.state.value[file]!!.isProcessed)
  }
}

/** Collects the events of [action]. Each call masks the event loggers until its own disposable is disposed. */
private fun collectLogEvents(parentDisposable: Disposable, action: () -> Unit): List<LogEvent> {
  val collection = Disposer.newDisposable(parentDisposable)
  try {
    return FUCollectorTestCase.collectLogEvents(collection, action)
  }
  finally {
    Disposer.dispose(collection)
  }
}

private class TestMergeProvider(
  private val mergeable: Set<VirtualFile>,
  private val binary: Set<VirtualFile> = emptySet(),
  private val base: String = "base\n",
  private val yours: String = "yours\n",
  private val theirs: String = "theirs\n",
) : MergeProvider2 {
  override fun loadRevisions(file: VirtualFile): MergeData {
    check(file in mergeable) { "A file that cannot be merged must not load revisions: ${file.name}" }
    return MergeData().apply {
      ORIGINAL = base.toByteArray()
      CURRENT = yours.toByteArray()
      LAST = theirs.toByteArray()
    }
  }

  override fun conflictResolvedForFile(file: VirtualFile) {}

  override fun isBinary(file: VirtualFile): Boolean = file in binary

  override fun createMergeSession(files: List<VirtualFile>): MergeSession = object : MergeSession {
    override fun getMergeInfoColumns(): Array<ColumnInfo<out Any?, out Any?>> = arrayOf()

    override fun canMerge(file: VirtualFile): Boolean = file in mergeable

    override fun conflictResolvedForFile(file: VirtualFile, resolution: MergeSession.Resolution) {}
  }
}
