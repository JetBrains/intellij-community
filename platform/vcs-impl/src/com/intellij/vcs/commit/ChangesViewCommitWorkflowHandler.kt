// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.vcs.commit

import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.EdtNoGetDataProvider
import com.intellij.openapi.progress.withBackgroundProgressIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectCloseListener
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vcs.CheckinProjectPanel
import com.intellij.openapi.vcs.FilePath
import com.intellij.openapi.vcs.VcsBundle
import com.intellij.openapi.vcs.VcsDataKeys
import com.intellij.openapi.vcs.changes.Change
import com.intellij.openapi.vcs.changes.ChangeListChange
import com.intellij.openapi.vcs.changes.ChangeListData
import com.intellij.openapi.vcs.changes.ChangeListManager
import com.intellij.openapi.vcs.changes.ChangeListManagerEx
import com.intellij.openapi.vcs.changes.ChangesUtil
import com.intellij.openapi.vcs.changes.LocalChangeList
import com.intellij.openapi.vcs.changes.author
import com.intellij.openapi.vcs.changes.authorDate
import com.intellij.openapi.vcs.impl.LineStatusTrackerManager
import com.intellij.util.EventDispatcher
import com.intellij.util.containers.CollectionFactory
import org.jetbrains.annotations.ApiStatus
import java.util.EventListener

private fun Collection<Change>.toPartialAwareSet() =
  CollectionFactory.createCustomHashingStrategySet(ChangeListChange.HASHING_STRATEGY)
    .also { it.addAll(this) }

@ApiStatus.Internal
class ChangesViewCommitWorkflowHandler(
  override val workflow: ChangesViewCommitWorkflow,
  override val ui: ChangesViewCommitPanel,
) : NonModalCommitWorkflowHandler<ChangesViewCommitWorkflow, ChangesViewCommitWorkflowUi>(),
    CommitAuthorListener,
    ProjectCloseListener {

  override val commitPanel: CheckinProjectPanel = CommitProjectPanelAdapter(this)
  override val amendCommitHandler: NonModalAmendCommitHandler = NonModalAmendCommitHandler(this)
  override val commitAuthorTracker: CommitAuthorTracker get() = ui

  private fun getCommitState(): ChangeListCommitState {
    val changes = getIncludedChanges()
    val changeList = workflow.getAffectedChangeList(changes)
    return ChangeListCommitState(changeList, changes, getCommitMessage())
  }

  private val activityEventDispatcher = EventDispatcher.create(ActivityListener::class.java)

  private val changeListManager = ChangeListManagerEx.getInstanceEx(project)
  private var knownActiveChanges: Collection<Change> = emptyList()
  private var knownActiveResolvedConflicts: Set<Any> = emptySet()

  private val inclusionModel = PartialCommitInclusionModel(project)

  private var currentChangeList: LocalChangeList = changeListManager.defaultChangeList
  private val commitMessagePolicy = ChangesViewCommitMessagePolicy(project, ui.commitMessageUi, currentChangeList)

  init {
    Disposer.register(this, inclusionModel)
    Disposer.register(this, ui)

    workflow.addListener(this, this)
    workflow.addVcsCommitListener(NonModalCommitStateCleaner(), this)
    workflow.addVcsCommitListener(PostCommitChecksRunner(), this)

    ui.addCommitAuthorListener(this, this)
    ui.addExecutorListener(this, this)
    ui.addDataProvider(EdtNoGetDataProvider { sink -> uiDataSnapshot(sink) })
    ui.addInclusionListener(this, this)
    ui.setInclusionModel(inclusionModel)
    Disposer.register(inclusionModel, Disposable { ui.setInclusionModel(null) })
    ui.setCompletionContext(changeListManager.changeLists)

    setupDumbModeTracking()
    setupCommitHandlersTracking()
    setupCommitChecksResultTracking()

    vcsesChanged() // as currently vcses are set before handler subscribes to corresponding event
    changeListDataChanged()

    if (isToggleMode()) deactivate(false)

    val busConnection = project.messageBus.connect(this)
    busConnection.subscribe(ProjectCloseListener.TOPIC, this)

    commitMessagePolicy.init()
    Disposer.register(this, commitMessagePolicy)
  }

  override fun uiDataSnapshot(sink: DataSink) {
    super.uiDataSnapshot(sink)
    if (!isActive) {
      sink.setNull(VcsDataKeys.COMMIT_WORKFLOW_HANDLER)
      sink.setNull(VcsDataKeys.COMMIT_WORKFLOW_UI)
      sink.setNull(VcsDataKeys.COMMIT_MESSAGE_CONTROL)
    }
  }

  override fun commitOptionsCreated() {
    commitOptions.changeListChanged(currentChangeList)
  }

  override fun executionEnded() {
    super.executionEnded()
    ui.endExecution()
  }

  fun synchronizeInclusion(changeLists: List<LocalChangeList>, unversionedFiles: List<FilePath>) {
    val resolvedConflictsInclusion = getResolvedConflictsInclusion()
    if (resolvedConflictsInclusion.isNotEmpty()) {
      inclusionModel.addInclusion(resolvedConflictsInclusion)
    }
    knownActiveResolvedConflicts = resolvedConflictsInclusion

    if (!isInclusionEmpty()) {
      val possibleInclusion = CollectionFactory.createCustomHashingStrategySet(ChangeListChange.HASHING_STRATEGY)
      possibleInclusion.addAll(resolvedConflictsInclusion)
      possibleInclusion.addAll(changeLists.asSequence().flatMap { it.changes })
      possibleInclusion.addAll(unversionedFiles)

      inclusionModel.retainInclusion(possibleInclusion)
    }

    if (knownActiveChanges.isNotEmpty()) {
      val activeChanges = changeListManager.defaultChangeList.changes
      knownActiveChanges = knownActiveChanges.intersect(activeChanges)
    }

    inclusionModel.changeLists = changeLists
    ui.setCompletionContext(changeLists)
  }

  private fun getResolvedConflictsInclusion(): Set<Any> {
    val resolvedPaths = changeListManager.resolvedConflictPaths
    if (resolvedPaths.isEmpty()) return emptySet()

    val resolvedPathsSet = resolvedPaths.toSet()
    val defaultChangeList = changeListManager.defaultChangeList

    val resolvedChanges = mutableSetOf<Change>()
    val changesPaths = mutableSetOf<FilePath>()
    for (change in defaultChangeList.changes) {
      val filePath = ChangesUtil.getFilePath(change)
      if (filePath in resolvedPathsSet) {
        resolvedChanges.add(change)
        changesPaths.add(filePath)
      }
    }
    val resolvedUnchanged = resolvedPaths.filter { it !in changesPaths }
    return resolvedChanges + resolvedUnchanged
  }

  fun setCommitState(changeList: LocalChangeList, items: Collection<Any>, force: Boolean) {
    setInclusion(items, force)
    setSelection(changeList)
  }

  private fun setInclusion(items: Collection<Any>, force: Boolean) {
    val activeChanges = changeListManager.defaultChangeList.changes

    if (!isActive || force) {
      inclusionModel.clearInclusion()
      inclusionModel.addInclusion(items)

      knownActiveChanges = if (!isActive) activeChanges else emptyList()
    }
    else {
      // skip if we have inclusion from not active change lists
      if ((inclusionModel.getInclusion() - activeChanges.toPartialAwareSet()).filterIsInstance<Change>().isNotEmpty()) return

      // we have inclusion in active change list and/or unversioned files => include new active changes if any
      val newChanges = activeChanges - knownActiveChanges
      inclusionModel.addInclusion(newChanges)

      // include all active changes if nothing is included or the current inclusion included by default resolved conflicts
      if (isInclusionEmpty()) {
        inclusionModel.addInclusion(activeChanges)
      }
    }
  }

  private fun isInclusionEmpty(): Boolean {
    return inclusionModel.isInclusionEmpty()
  }

  private fun setSelection(changeList: LocalChangeList) {
    val inclusion = inclusionModel.getInclusion()
    val isChangeListFullyIncluded = changeList.changes.run { isNotEmpty() && all { it in inclusion } }

    if (isChangeListFullyIncluded) {
      ui.select(changeList)
      ui.expand(changeList)
    }
    else {
      ui.selectFirst(inclusion)
    }
  }

  val isActive: Boolean get() = ui.isActive
  fun activate(): Boolean = fireActivityStateChanged { ui.activate() }
  fun deactivate(isOnCommit: Boolean) {
    fireActivityStateChanged { ui.deactivate(isOnCommit) }
    if (isToggleMode()) {
      resetCommitChecksResult()
      ui.commitProgressUi.clearCommitCheckFailures()
      if (!isOnCommit) {
        LineStatusTrackerManager.getInstanceImpl(project).resetExcludedFromCommitMarkers()
      }
    }
  }

  fun resetActivation() {
    if (ui.host.hidesOnCommit) return
    val isToggleMode: Boolean = isToggleMode()
    if (isToggleMode && isActive) {
      deactivate(false) // disabled by default
    }
    if (!isToggleMode && !isActive) {
      activate() // should be always active
    }
  }

  fun addActivityListener(listener: ActivityListener) = activityEventDispatcher.addListener(listener)

  private fun <T> fireActivityStateChanged(block: () -> T): T {
    val oldValue = isActive
    return block().also { if (oldValue != isActive) activityEventDispatcher.multicaster.activityStateChanged() }
  }

  private fun setCurrentChangeList(newChangeList: LocalChangeList) {
    if (!ChangeListClassifierProvider.providesCommitMessage(project, newChangeList))
      return

    val oldChangeList = currentChangeList
    currentChangeList = newChangeList

    commitMessagePolicy.onChangelistChanged(newChangeList)
    if (oldChangeList.id != newChangeList.id) {
      commitOptions.changeListChanged(newChangeList)
    }
    if (oldChangeList.data != newChangeList.data) {
      changeListDataChanged()
    }
  }

  private fun changeListDataChanged() {
    ui.commitAuthor = currentChangeList.author
    ui.commitAuthorDate = currentChangeList.authorDate
  }

  override fun commitAuthorChanged() {
    val changeList = changeListManager.getChangeList(currentChangeList.id) ?: return
    if (ui.commitAuthor == changeList.author) return

    changeListManager.editChangeListData(changeList.name, ChangeListData.of(ui.commitAuthor, ui.commitAuthorDate))
  }

  override fun commitAuthorDateChanged() {
    val changeList = changeListManager.getChangeList(currentChangeList.id) ?: return
    if (ui.commitAuthorDate == changeList.authorDate) return

    changeListManager.editChangeListData(changeList.name, ChangeListData.of(ui.commitAuthor, ui.commitAuthorDate))
  }

  override fun inclusionChanged() {
    val inclusion = inclusionModel.getInclusion()
    val activeChanges = changeListManager.defaultChangeList.changes
    val includedActiveChanges = activeChanges.filter { it in inclusion }

    // ensure all included active changes are known => if user explicitly checks and unchecks some change, we know it is unchecked
    knownActiveChanges = knownActiveChanges.union(includedActiveChanges)

    setCurrentChangeList(workflow.getAffectedChangeList(inclusion.filterIsInstance<Change>()))
    super.inclusionChanged()
  }

  override fun beforeCommitChecksEnded(sessionInfo: CommitSessionInfo, result: CommitChecksResult) {
    super.beforeCommitChecksEnded(sessionInfo, result)
    if (result.shouldCommit) {
      // commit message could be changed during before-commit checks - ensure updated commit message is used for commit
      workflow.commitState = workflow.commitState.copy(getCommitMessage())

      if (isToggleMode() || ui.host.hidesOnCommit) deactivate(true)
    }
  }

  protected open fun isToggleMode(): Boolean {
    val commitMode = CommitModeManager.getInstance(project).getCurrentCommitMode()
    return commitMode is CommitMode.NonModalCommitMode && commitMode.isToggleMode
  }

  override suspend fun updateWorkflow(sessionInfo: CommitSessionInfo): Boolean {
    if (!addUnversionedFiles(sessionInfo)) return false

    refreshLocalChanges()

    workflow.commitState = getCommitState()
    return configureCommitSession(project, sessionInfo,
                                  workflow.commitState.changes,
                                  workflow.commitState.commitMessage)
  }

  private suspend fun addUnversionedFiles(sessionInfo: CommitSessionInfo): Boolean {
    if (sessionInfo.isVcsCommit) {
      return withBackgroundProgressIndicator(project, VcsBundle.message("progress.title.adding.files.to.vcs")) {
        val changeList = workflow.getAffectedChangeList(getIncludedChanges())
        addUnversionedFiles(project, getIncludedUnversionedFiles(), changeList, inclusionModel)
      }
    }
    return true
  }

  private suspend fun refreshLocalChanges() {
    withBackgroundProgressIndicator(project, VcsBundle.message("commit.progress.title")) {
      ChangeListManager.getInstance(project).awaitUpdate()
      ui.refreshChangesViewBeforeCommit()
    }
  }

  override fun saveCommitMessageBeforeCommit() {
    commitMessagePolicy.onBeforeCommit()
  }

  // save state on project close
  // using this method ensures change list comment and commit options are updated before project state persisting
  override fun projectClosingBeforeSave(project: Project) {
    commitMessagePolicy.saveStateOnDispose()
    saveStateBeforeDispose()
    disposeCommitOptions()
  }

  // save state on other events - like "settings changed to use commit dialog"
  override fun dispose() {
    saveStateBeforeDispose()

    super.dispose()
  }

  private fun saveStateBeforeDispose() {
    commitOptions.saveState()
  }

  interface ActivityListener : EventListener {
    fun activityStateChanged()
  }

  private inner class NonModalCommitStateCleaner : CommitStateCleaner() {

    override fun onSuccess() {
      commitMessagePolicy.onAfterCommit()
      super.onSuccess()
    }
  }
}
