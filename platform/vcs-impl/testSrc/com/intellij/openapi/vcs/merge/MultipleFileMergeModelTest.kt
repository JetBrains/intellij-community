// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.merge

import com.intellij.diff.merge.IterativeResolveSupport
import com.intellij.diff.merge.MergeRequest
import com.intellij.diff.merge.MergeResult
import com.intellij.diff.statistics.FileOpenedFrom
import com.intellij.diff.statistics.SideAppliedFrom
import com.intellij.diff.util.Side
import com.intellij.internal.statistic.FUCollectorTestCase
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vcs.FilePath
import com.intellij.openapi.vcs.VcsConfiguration
import com.intellij.openapi.vcs.VcsException
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.ui.ColumnInfo
import com.intellij.vcsUtil.VcsUtil
import com.jetbrains.fus.reporting.model.lion3.LogEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@TestApplication
internal class MultipleFileMergeModelTest {
  private val projectFixture = projectFixture()
  private val project: Project get() = projectFixture.get()

  @Test
  fun fileThatCannotBeMergedGetsNoMergeModelAndNeverOpens(): Unit = timeoutRunBlocking {
    // A merge model must be disposed on the EDT
    val disposable = Disposer.newDisposable()
    try {
      val mergeable = LightVirtualFile("file.txt", "text")
      val unmergeable = LightVirtualFile("submodule", "")
      val model = createModel(listOf(mergeable, unmergeable), TestMergeProvider(mergeable = setOf(mergeable)), disposable)

      assertEquals(MergeModelResult.Skipped, model.prepareMergeModel(unmergeable))
      withContext(Dispatchers.EDT) {
        model.showMergeViewers(listOf(unmergeable), FileOpenedFrom.RESOLVE_BUTTON)
      }
      val mergeRequest = model.awaitMergeRequestToShow()
      // The viewer opens the file that can be merged. The selected file gets no merge model.
      assertNotNull(model.state.value[mergeable]!!.changes)
      assertNull(model.state.value[unmergeable]!!.changes)

      withContext(Dispatchers.EDT) {
        mergeRequest.applyResult(MergeResult.CANCEL)
        model.onMergeViewerClosed()
      }
      model.awaitOperation()
    }
    finally {
      withContext(Dispatchers.EDT) { Disposer.dispose(disposable) }
    }
  }

  @Test
  fun stateFollowsTheMergeModelAndTheProcessedFiles(): Unit = timeoutRunBlocking {
    val disposable = Disposer.newDisposable()
    try {
      val file = LightVirtualFile("file.txt", "")
      val model = createModel(listOf(file), TestMergeProvider(mergeable = setOf(file)), disposable)
      assertNull(model.state.value[file]!!.changes)

      assertEquals(MergeModelResult.Prepared, model.prepareMergeModel(file))
      assertEquals(MergeChangesState(all = 1, resolved = 0, resolvedConflicts = 0, hasAutoResolvableChanges = false, isReviewed = false),
                   model.state.value[file]!!.changes)

      // A change in the merge viewer reaches the state when the viewer closes
      withContext(Dispatchers.EDT) { model.showMergeViewers(listOf(file), FileOpenedFrom.RESOLVE_BUTTON) }
      val mergeRequest = model.awaitMergeRequestToShow()
      withContext(Dispatchers.EDT) {
        IterativeResolveSupport.getData(mergeRequest)!!.acceptRevisionForSide(Side.RIGHT)
        mergeRequest.applyResult(MergeResult.CANCEL)
        model.onMergeViewerClosed()
      }
      model.awaitOperation()
      assertEquals(1, model.state.value[file]!!.changes!!.resolved)

      withContext(Dispatchers.EDT) { model.revertResolution(listOf(file)) }
      assertNull(model.state.value[file]!!.changes)

      assertEquals(MergeModelResult.Prepared, model.prepareMergeModel(file))
      model.runOperation { acceptSide(listOf(file), Side.LEFT, SideAppliedFrom.BUTTON) }
      assertEquals(MergeChangesState(all = 1, resolved = 1, resolvedConflicts = 1, hasAutoResolvableChanges = false, isReviewed = true),
                   model.state.value[file]!!.changes)

      model.markFilesProcessed(listOf(file), MergeSession.Resolution.AcceptedYours)
      assertTrue(model.state.value[file]!!.isProcessed)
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
      val model = createModel(listOf(binary, mergeable, unmergeable), provider, disposable)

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
      val model = createModel(listOf(file), TestMergeProvider(mergeable = setOf(file)), disposable)

      val events = collectLogEvents(disposable) {
        runBlocking { model.runOperation { resolveSimpleConflicts() } }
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
      val model = createModel(listOf(file), provider, disposable)
      assertEquals(MergeModelResult.Prepared, model.prepareMergeModel(file))
      // The user sees the file in the merge viewer, and closes the viewer
      withContext(Dispatchers.EDT) { model.applyViewerResult(file, MergeResult.CANCEL) }
      assertEquals(MergeChangesState(all = 2, resolved = 0, resolvedConflicts = 0, hasAutoResolvableChanges = true, isReviewed = true),
                   model.state.value[file]!!.changes)

      model.runOperation { resolveSimpleConflicts() }

      assertEquals(MergeChangesState(all = 2, resolved = 2, resolvedConflicts = 0, hasAutoResolvableChanges = false, isReviewed = false),
                   model.state.value[file]!!.changes)
    }
    finally {
      withContext(Dispatchers.EDT) { Disposer.dispose(disposable) }
    }
  }

  @Test
  fun loadErrorStaysInTheStateUntilTheUserDismissesIt(): Unit = timeoutRunBlocking {
    val disposable = Disposer.newDisposable()
    try {
      val file = LightVirtualFile("file.txt", "")
      val error = VcsException("The revisions do not load")
      val model = createModel(listOf(file), TestMergeProvider(mergeable = setOf(file), loadErrors = mapOf(file to error)), disposable)

      model.runOperation { showMergeViewers(listOf(file), FileOpenedFrom.RESOLVE_BUTTON) }
      assertEquals(MergeConflictsMessage.RevisionsNotLoaded(file, error.message), model.state.value.message)

      withContext(Dispatchers.EDT) { model.dismissMessage() }
      assertNull(model.state.value.message)
    }
    finally {
      withContext(Dispatchers.EDT) { Disposer.dispose(disposable) }
    }
  }

  @Test
  fun revisionsOfAFileLoadOnceWhileTheDialogIsOpen(): Unit = timeoutRunBlocking {
    val disposable = Disposer.newDisposable()
    try {
      val file = LightVirtualFile("file.txt", "")
      val provider = TestMergeProvider(mergeable = setOf(file))
      val model = createModel(listOf(file), provider, disposable)

      model.runOperation { resolveSimpleConflicts() }
      withContext(Dispatchers.EDT) { model.showMergeViewers(listOf(file), FileOpenedFrom.RESOLVE_BUTTON) }
      val mergeRequest = model.awaitMergeRequestToShow()
      withContext(Dispatchers.EDT) {
        mergeRequest.applyResult(MergeResult.CANCEL)
        model.onMergeViewerClosed()
      }
      model.awaitOperation()

      // The merge viewer reuses the revisions that Resolve All Simple Conflicts loaded
      assertEquals(listOf(file), provider.loadedFiles)
    }
    finally {
      withContext(Dispatchers.EDT) { Disposer.dispose(disposable) }
    }
  }

  @Test
  fun resolveSimpleConflictsLoadsNoBinaryFile(): Unit = timeoutRunBlocking {
    val disposable = Disposer.newDisposable()
    try {
      val binary = LightVirtualFile("a.png", "")
      val text = LightVirtualFile("b.txt", "")
      val provider = TestMergeProvider(mergeable = setOf(binary, text), binary = setOf(binary))
      val model = createModel(listOf(binary, text), provider, disposable)

      model.runOperation { resolveSimpleConflicts() }

      // A binary file gets no merge model, so its revisions stay unloaded
      assertEquals(listOf(text), provider.loadedFiles)
    }
    finally {
      withContext(Dispatchers.EDT) { Disposer.dispose(disposable) }
    }
  }

  @Test
  fun resolveSimpleConflictsLoadsTheRevisionsOfSeveralFilesAtOnce(): Unit = timeoutRunBlocking {
    val disposable = Disposer.newDisposable()
    try {
      val first = LightVirtualFile("a.txt", "")
      val second = LightVirtualFile("b.txt", "")
      // Each load waits until the other load starts, so the loads end only when they run at the same time
      val loads = CountDownLatch(2)
      val provider = TestMergeProvider(mergeable = setOf(first, second), onLoad = {
        loads.countDown()
        check(loads.await(5, TimeUnit.SECONDS)) { "The revisions of the files did not load at the same time" }
      })
      val model = createModel(listOf(first, second), provider, disposable)

      model.runOperation { resolveSimpleConflicts() }

      assertNotNull(model.state.value[first]!!.changes)
      assertNotNull(model.state.value[second]!!.changes)
      assertEquals(setOf(first, second), provider.loadedFiles.toSet())
    }
    finally {
      withContext(Dispatchers.EDT) { Disposer.dispose(disposable) }
    }
  }

  @Test
  fun nextFileLoadsWhileTheMergeViewerShowsAFile(): Unit = timeoutRunBlocking {
    val disposable = Disposer.newDisposable()
    try {
      val first = LightVirtualFile("a.txt", "")
      val second = LightVirtualFile("b.txt", "")
      val secondLoaded = CompletableDeferred<Unit>()
      val provider = TestMergeProvider(mergeable = setOf(first, second), onLoad = { if (it == second) secondLoaded.complete(Unit) })
      val model = createModel(listOf(first, second), provider, disposable)

      withContext(Dispatchers.EDT) { model.showMergeViewers(listOf(first), FileOpenedFrom.RESOLVE_BUTTON) }
      val mergeRequest = model.awaitMergeRequestToShow()
      // The viewer of the first file is open, and the user did not open the second file yet
      secondLoaded.await()
      withContext(Dispatchers.EDT) {
        mergeRequest.applyResult(MergeResult.CANCEL)
        model.onMergeViewerClosed()
      }
      model.awaitOperation()
      model.openAndCancel(second)

      // Each file loads once. The second file starts to load while the first one loads.
      assertEquals(listOf(first, second), provider.loadedFiles.sortedBy { it.name })
    }
    finally {
      withContext(Dispatchers.EDT) { Disposer.dispose(disposable) }
    }
  }

  @Test
  fun openOfAFileWaitsForTheRunningPreloadOfTheFile(): Unit = timeoutRunBlocking {
    val disposable = Disposer.newDisposable()
    try {
      val file = LightVirtualFile("file.txt", "")
      val preloadStarted = CompletableDeferred<Unit>()
      val preloadCanEnd = CountDownLatch(1)
      val provider = TestMergeProvider(mergeable = setOf(file), onLoad = {
        preloadStarted.complete(Unit)
        check(preloadCanEnd.await(5, TimeUnit.SECONDS)) { "The test did not let the preload end" }
      })
      val model = createModel(listOf(file), provider, disposable)

      withContext(Dispatchers.EDT) { model.preloadFirstFileToOpen(emptyList()) }
      preloadStarted.await()
      withContext(Dispatchers.EDT) { model.showMergeViewers(listOf(file), FileOpenedFrom.RESOLVE_BUTTON) }
      preloadCanEnd.countDown()
      val mergeRequest = model.awaitMergeRequestToShow()
      withContext(Dispatchers.EDT) {
        mergeRequest.applyResult(MergeResult.CANCEL)
        model.onMergeViewerClosed()
      }
      model.awaitOperation()

      assertEquals(listOf(file), provider.loadedFiles)
    }
    finally {
      withContext(Dispatchers.EDT) { Disposer.dispose(disposable) }
    }
  }

  @Test
  fun openOfAPreloadedFileUsesTheTitlesOfThePreload(): Unit = timeoutRunBlocking {
    val disposable = Disposer.newDisposable()
    try {
      val file = LightVirtualFile("file.txt", "")
      val titleFiles = CopyOnWriteArrayList<FilePath>()
      val titlesComputed = CompletableDeferred<Unit>()
      val customizer = object : MergeDialogCustomizer() {
        override fun getTitleCustomizerList(file: FilePath): MergeDialogCustomizer.DiffEditorTitleCustomizerList {
          titleFiles.add(file)
          titlesComputed.complete(Unit)
          return MergeDialogCustomizer.DEFAULT_CUSTOMIZER_LIST
        }
      }
      val model = createModel(listOf(file), TestMergeProvider(mergeable = setOf(file)), disposable, mergeDialogCustomizer = customizer)

      withContext(Dispatchers.EDT) { model.preloadFirstFileToOpen(emptyList()) }
      titlesComputed.await()
      model.openAndCancel(file)

      // The preload computed the titles, and the open took them
      assertEquals(listOf(VcsUtil.getFilePath(file)), titleFiles)
    }
    finally {
      withContext(Dispatchers.EDT) { Disposer.dispose(disposable) }
    }
  }

  @Test
  fun selectionThatChangesFastPreloadsOnlyTheLastSelectedFile(): Unit = timeoutRunBlocking {
    val disposable = Disposer.newDisposable()
    try {
      val first = LightVirtualFile("a.txt", "")
      val second = LightVirtualFile("b.txt", "")
      val secondLoaded = CompletableDeferred<Unit>()
      val provider = TestMergeProvider(mergeable = setOf(first, second), onLoad = { if (it == second) secondLoaded.complete(Unit) })
      val model = createModel(listOf(first, second), provider, disposable)

      withContext(Dispatchers.EDT) {
        model.preloadFirstFileToOpen(listOf(first))
        model.preloadFirstFileToOpen(listOf(second))
      }
      secondLoaded.await()

      assertEquals(listOf(second), provider.loadedFiles)
    }
    finally {
      withContext(Dispatchers.EDT) { Disposer.dispose(disposable) }
    }
  }

  @Test
  fun resolveSimpleConflictsGoesOnAfterAFileThatDoesNotLoad(): Unit = timeoutRunBlocking {
    val disposable = Disposer.newDisposable()
    try {
      // The table order puts a file that does not load first, and another one last
      val first = LightVirtualFile("a.txt", "")
      val text = LightVirtualFile("b.txt", "")
      val last = LightVirtualFile("c.txt", "")
      val firstError = VcsException("The revisions of the first file do not load")
      val lastError = VcsException("The revisions of the last file do not load")
      val provider = createPartlyResolvableProvider(text, loadErrors = mapOf(first to firstError, last to lastError))
      val model = createModel(listOf(first, text, last), provider, disposable)

      model.runOperation { resolveSimpleConflicts() }

      assertEquals(2, model.state.value[text]!!.changes!!.resolved)
      // The dialog shows the error of the first file only
      assertEquals(MergeConflictsMessage.RevisionsNotLoaded(first, firstError.message), model.state.value.message)
      // The action can run again for the file that did not load
      assertEquals(AutoResolveState.Finished(resolvedChanges = 2, unresolvedChanges = 1, filesWithUnresolvedChanges = 1,
                                             canRunAgain = true),
                   model.state.value.autoResolve)
    }
    finally {
      withContext(Dispatchers.EDT) { Disposer.dispose(disposable) }
    }
  }

  @Test
  fun acceptGoesOnAfterAFileThatDoesNotLoad(): Unit = timeoutRunBlocking {
    val disposable = Disposer.newDisposable()
    try {
      // Neither file gets a merge model, so the merge session takes the content of the side for both
      val failing = LightVirtualFile("a.txt", "")
      val binary = LightVirtualFile("b.png", "")
      val error = VcsException("The revisions do not load")
      val provider = TestMergeProvider(mergeable = setOf(failing, binary), binary = setOf(binary), loadErrors = mapOf(failing to error))
      val model = createModel(listOf(failing, binary), provider, disposable)

      model.runOperation { acceptSide(listOf(failing, binary), Side.LEFT, SideAppliedFrom.CONTEXT_MENU) }

      assertEquals(MergeConflictsMessage.RevisionsNotLoaded(failing, error.message), model.state.value.message)
      assertFalse(model.state.value[failing]!!.isProcessed)
      assertTrue(model.state.value[binary]!!.isProcessed)
      assertEquals("yours\n", String(binary.contentsToByteArray()))
    }
    finally {
      withContext(Dispatchers.EDT) { Disposer.dispose(disposable) }
    }
  }

  @Test
  fun actionDuringAnOperationStartsNothing(): Unit = timeoutRunBlocking {
    val disposable = Disposer.newDisposable()
    try {
      val text = LightVirtualFile("file.txt", "")
      val model = createModel(listOf(text), createPartlyResolvableProvider(text), disposable)
      model.runOperation { resolveSimpleConflicts() }
      val resultBefore = model.state.value.autoResolve

      withContext(Dispatchers.EDT) { model.showMergeViewers(listOf(text), FileOpenedFrom.RESOLVE_BUTTON) }
      val mergeRequest = model.awaitMergeRequestToShow()
      // The operation waits for the merge viewer
      withContext(Dispatchers.EDT) {
        model.resolveSimpleConflicts()
        model.revertResolution(listOf(text))
        mergeRequest.applyResult(MergeResult.CANCEL)
        model.onMergeViewerClosed()
      }
      model.awaitOperation()

      assertSame(resultBefore, model.state.value.autoResolve)
      assertEquals(2, model.state.value[text]!!.changes!!.resolved)
      assertFalse(model.state.value.isOperationRunning)
    }
    finally {
      withContext(Dispatchers.EDT) { Disposer.dispose(disposable) }
    }
  }

  @Test
  fun operationIsRunningFromItsStart(): Unit = timeoutRunBlocking {
    val disposable = Disposer.newDisposable()
    try {
      val file = LightVirtualFile("file.txt", "")
      val model = createModel(listOf(file), TestMergeProvider(mergeable = setOf(file)), disposable)

      withContext(Dispatchers.EDT) {
        model.showMergeViewers(listOf(file), FileOpenedFrom.RESOLVE_BUTTON)
        // A close or a Revert right after the start must see the run
        assertTrue(model.state.value.isOperationRunning)
      }
      val mergeRequest = model.awaitMergeRequestToShow()
      withContext(Dispatchers.EDT) {
        mergeRequest.applyResult(MergeResult.CANCEL)
        model.onMergeViewerClosed()
      }
      model.awaitOperation()

      assertFalse(model.state.value.isOperationRunning)
    }
    finally {
      withContext(Dispatchers.EDT) { Disposer.dispose(disposable) }
    }
  }

  @Test
  fun operationThatNeverStartsEndsItsRun(): Unit = timeoutRunBlocking {
    val disposable = Disposer.newDisposable()
    try {
      val file = LightVirtualFile("file.txt", "")
      val model = createModel(listOf(file), TestMergeProvider(mergeable = setOf(file)), disposable)
      // The disposal of the dialog cancels the scope of the model
      withContext(Dispatchers.EDT) { Disposer.dispose(disposable) }

      model.runOperation { resolveSimpleConflicts() }

      assertFalse(model.state.value.isOperationRunning)
    }
    finally {
      withContext(Dispatchers.EDT) { Disposer.dispose(disposable) }
    }
  }

  @Test
  fun groupingOfTheTableIsPublishedAndKept(): Unit = timeoutRunBlocking {
    val disposable = Disposer.newDisposable()
    val configuration = VcsConfiguration.getInstance(project)
    val isGrouped = configuration.GROUP_MULTIFILE_MERGE_BY_DIRECTORY
    try {
      val file = LightVirtualFile("file.txt", "")
      val model = createModel(listOf(file), TestMergeProvider(mergeable = setOf(file)), disposable)
      assertEquals(isGrouped, model.state.value.isGroupedByDirectory)

      withContext(Dispatchers.EDT) { model.setGroupedByDirectory(!isGrouped) }

      assertEquals(!isGrouped, model.state.value.isGroupedByDirectory)
      assertEquals(!isGrouped, configuration.GROUP_MULTIFILE_MERGE_BY_DIRECTORY)
    }
    finally {
      configuration.GROUP_MULTIFILE_MERGE_BY_DIRECTORY = isGrouped
      withContext(Dispatchers.EDT) { Disposer.dispose(disposable) }
    }
  }

  @Test
  fun closeGoesOnAfterAFileThatTheMergeSessionFailsToMark(): Unit = timeoutRunBlocking {
    val disposable = Disposer.newDisposable()
    try {
      val failing = LightVirtualFile("a.txt", "")
      val other = LightVirtualFile("b.txt", "")
      val failure = IllegalStateException("The VCS cannot mark the file")
      val provider = TestMergeProvider(mergeable = setOf(failing, other), markErrors = mapOf(failing to failure))
      val model = createModel(listOf(failing, other), provider, disposable)
      // The close marks the files of each resolution in one call, so the files go into two calls
      model.runOperation { acceptSide(listOf(failing), Side.LEFT, SideAppliedFrom.BUTTON) }
      model.runOperation { acceptSide(listOf(other), Side.RIGHT, SideAppliedFrom.BUTTON) }
      assertTrue(model.state.value.areUnprocessedFilesResolved)

      val loggedErrors = CopyOnWriteArrayList<Throwable>()
      val errorProcessor = object : LoggedErrorProcessor() {
        override fun processError(category: String, message: String, details: Array<String>, t: Throwable?): Set<Action> {
          t?.let(loggedErrors::add)
          return Action.NONE
        }
      }
      withContext(Dispatchers.EDT) { LoggedErrorProcessor.executeWith(errorProcessor).use { model.finishResolution() } }

      assertEquals(listOf<Throwable>(failure), loggedErrors)
      assertFalse(model.state.value[failing]!!.isProcessed)
      assertTrue(model.state.value[other]!!.isProcessed)
    }
    finally {
      withContext(Dispatchers.EDT) { Disposer.dispose(disposable) }
    }
  }

  @Test
  fun closeMarksTheFilesOfEachResolutionInOneCall(): Unit = timeoutRunBlocking {
    val disposable = Disposer.newDisposable()
    try {
      val first = LightVirtualFile("a.txt", "")
      val second = LightVirtualFile("b.txt", "")
      val third = LightVirtualFile("c.txt", "")
      val provider = TestMergeProvider(mergeable = setOf(first, second, third))
      val model = createModel(listOf(first, second, third), provider, disposable)
      model.runOperation { acceptSide(listOf(first, second), Side.LEFT, SideAppliedFrom.BUTTON) }
      model.runOperation { acceptSide(listOf(third), Side.RIGHT, SideAppliedFrom.BUTTON) }

      withContext(Dispatchers.EDT) { model.finishResolution() }

      assertEquals(setOf(setOf(first, second) to MergeSession.Resolution.AcceptedYours,
                         setOf(third) to MergeSession.Resolution.AcceptedTheirs),
                   provider.markCalls.map { [files, resolution] -> files.toSet() to resolution }.toSet())
      assertTrue(model.state.value.files.all { it.isProcessed })
    }
    finally {
      withContext(Dispatchers.EDT) { Disposer.dispose(disposable) }
    }
  }

  /** Creates a model whose operations run until the [disposable] is disposed. */
  private fun createModel(
    files: List<VirtualFile>,
    provider: MergeProvider,
    disposable: Disposable,
    beforeResolve: (List<VirtualFile>) -> Boolean = { true },
    mergeDialogCustomizer: MergeDialogCustomizer = MergeDialogCustomizer(),
  ): MultipleFileMergeModel = MultipleFileMergeModel(project = project,
                                                     files = files,
                                                     mergeProvider = provider,
                                                     mergeDialogCustomizer = mergeDialogCustomizer,
                                                     vcsConfiguration = VcsConfiguration.getInstance(project),
                                                     beforeResolve = beforeResolve,
                                                     modalTaskOwner = ModalTaskOwner.project(project),
                                                     parentDisposable = disposable)
}

/**
 * A provider of two changes without a conflict and one conflict for the [text] file, so Resolve All Simple Conflicts resolves it partly.
 * The revisions of each file of [loadErrors] do not load.
 */
private fun createPartlyResolvableProvider(
  text: VirtualFile,
  vararg binary: VirtualFile,
  loadErrors: Map<VirtualFile, VcsException> = emptyMap(),
): TestMergeProvider =
  TestMergeProvider(mergeable = setOf(text) + loadErrors.keys,
                    binary = binary.toSet(),
                    loadErrors = loadErrors,
                    base = "alpha\n=\nbeta\n=\ngamma\n",
                    yours = "ALPHA\n=\nmine\n=\ngamma\n",
                    theirs = "alpha\n=\ntheirs\n=\nGAMMA\n")

/** Starts an operation of the model on the EDT, as an action of the user does, and waits for its end. */
private suspend fun MultipleFileMergeModel.runOperation(start: MultipleFileMergeModel.() -> Unit) {
  withContext(Dispatchers.EDT) { start() }
  awaitOperation()
}

/** Opens the [file] in the merge viewer, cancels the viewer, and waits for the end of the operation. */
private suspend fun MultipleFileMergeModel.openAndCancel(file: VirtualFile) {
  withContext(Dispatchers.EDT) { showMergeViewers(listOf(file), FileOpenedFrom.RESOLVE_BUTTON) }
  val mergeRequest = awaitMergeRequestToShow()
  withContext(Dispatchers.EDT) {
    mergeRequest.applyResult(MergeResult.CANCEL)
    onMergeViewerClosed()
  }
  awaitOperation()
}

/** Waits until the running operation publishes a merge request for the merge viewer. */
private suspend fun MultipleFileMergeModel.awaitMergeRequestToShow(): MergeRequest = state.mapNotNull { it.mergeRequestToShow }.first()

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
  private val loadErrors: Map<VirtualFile, VcsException> = emptyMap(),
  private val markErrors: Map<VirtualFile, RuntimeException> = emptyMap(),
  private val onLoad: (VirtualFile) -> Unit = {},
) : MergeProvider2 {
  /** The files whose revisions loaded, once for each load. */
  val loadedFiles: MutableList<VirtualFile> = CopyOnWriteArrayList()

  /** The files and the resolution of each call of the merge session that marks files processed. */
  val markCalls: MutableList<Pair<List<VirtualFile>, MergeSession.Resolution>> = CopyOnWriteArrayList()

  override fun loadRevisions(file: VirtualFile): MergeData {
    check(file in mergeable) { "A file that cannot be merged must not load revisions: ${file.name}" }
    onLoad(file)
    loadErrors[file]?.let { throw it }
    loadedFiles.add(file)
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

    override fun conflictResolvedForFile(file: VirtualFile, resolution: MergeSession.Resolution) {
      conflictResolvedForFiles(listOf(file), resolution)
    }

    override fun conflictResolvedForFiles(files: List<VirtualFile>, resolution: MergeSession.Resolution) {
      markCalls.add(files.toList() to resolution)
      files.forEach { file -> markErrors[file]?.let { throw it } }
    }
  }
}
