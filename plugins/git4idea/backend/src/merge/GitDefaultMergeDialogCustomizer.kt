// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.merge

import com.intellij.diff.DiffEditorTitleCustomizer
import com.intellij.diff.util.DiffUtil
import com.intellij.dvcs.DvcsUtil
import com.intellij.dvcs.repo.Repository
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.diagnostic.getOrHandleException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.text.HtmlBuilder
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.openapi.util.text.HtmlChunk.br
import com.intellij.openapi.util.text.HtmlChunk.text
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vcs.FilePath
import com.intellij.openapi.vcs.VcsException
import com.intellij.openapi.vcs.changes.Change
import com.intellij.openapi.vcs.changes.committed.CommittedChangesTreeBrowser
import com.intellij.openapi.vcs.changes.ui.ChangeListViewerDialog
import com.intellij.openapi.vcs.changes.ui.LoadingCommittedChangeListPanel
import com.intellij.openapi.vcs.merge.MergeDialogCustomizer
import com.intellij.openapi.vfs.CharsetToolkit
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.components.BorderLayoutPanel
import com.intellij.vcs.log.Hash
import com.intellij.vcs.log.VcsCommitMetadata
import com.intellij.vcs.log.impl.VcsCommitMetadataImpl
import com.intellij.vcs.log.ui.details.MultipleCommitInfoDialog
import com.intellij.vcs.log.util.VcsLogUtil
import git4idea.GitUtil.CHERRY_PICK_HEAD
import git4idea.GitUtil.HEAD
import git4idea.GitUtil.REBASE_HEAD
import git4idea.GitUtil.getHead
import git4idea.GitUtil.getRepositories
import git4idea.GitUtil.getRepositoriesForFiles
import git4idea.changes.GitChangeUtils
import git4idea.history.GitCommitRequirements
import git4idea.history.GitHistoryUtils
import git4idea.history.GitLogUtil
import git4idea.history.GitLogUtil.readFullDetails
import git4idea.history.GitLogUtil.readFullDetailsForHashes
import git4idea.i18n.GitBundle
import git4idea.i18n.GitBundleExtensions.html
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryManager
import org.jetbrains.annotations.Nls
import java.util.concurrent.ConcurrentHashMap
import javax.swing.JPanel

private val LOG = logger<GitDefaultMergeDialogCustomizer>()

internal open class GitDefaultMergeDialogCustomizer(
  private val project: Project
) : MergeDialogCustomizer() {
  /**
   * The titles of each root. The titles read the revisions of the operation in the root from git, and the conflicted files of a root
   * share them. So the customizer reads them once for each root, and again only after a change of the HEAD or of the operation.
   */
  private val titlesByRoot = ConcurrentHashMap<VirtualFile, RootTitles>()

  override fun getMultipleFileMergeDescription(files: Collection<VirtualFile>): @NlsContexts.Label String {
    val repos = getRepositoriesForFiles(project, files)
      .ifEmpty { getRepositories(project).filter { it.stagingAreaHolder.allConflicts.isNotEmpty() } }

    val mergeRefs = repos.mapNotNull { resolveMergeRef(it)?.presentable }.toSet()
    if (mergeRefs.isNotEmpty()) {
      val currentBranches = getCurrentBranchNameSet(repos)
      return html(
        "merge.dialog.description.merge.label.text",
        mergeRefs.size, text(getFirstBranch(mergeRefs)).bold(),
        currentBranches.size, text(getFirstBranch(currentBranches)).bold()
      )
    }

    val rebaseOntoRefs = repos.mapNotNull { resolveRebaseOntoRef(it) }
    if (rebaseOntoRefs.isNotEmpty()) {
      val singleCurrentBranch = getSingleCurrentBranchName(repos)
      val singleOntoRef = rebaseOntoRefs.toSet().singleOrNull()
      val singleRepo = repos.singleOrNull()
      return getDescriptionForRebase(
        singleRepo,
        singleCurrentBranch,
        singleOntoRef?.refName,
        singleOntoRef?.hash,
      )
    }

    val cherryPickCommitDetails = repos.mapNotNull { loadCherryPickCommitDetails(it) }
    if (cherryPickCommitDetails.isNotEmpty()) {
      val singleCherryPick = cherryPickCommitDetails.distinctBy { it.authorName + it.commitMessage }.singleOrNull()
      return html(
        "merge.dialog.description.cherry.pick.label.text",
        cherryPickCommitDetails.size, text(cherryPickCommitDetails.single().shortHash).code(),
        (singleCherryPick != null).toInt(),
        text(singleCherryPick?.authorName ?: ""),
        HtmlBuilder().append(br()).append(CommitMessagePreview.asHtmlChunk (singleCherryPick?.commitMessage ?: ""))
      )
    }

    return super.getMultipleFileMergeDescription(files)
  }

  override fun getTitleCustomizerList(file: FilePath): DiffEditorTitleCustomizerList {
    val repository = GitRepositoryManager.getInstance(project).getRepositoryForFileQuick(file)
                     ?: return GitMergeDialogCustomizerHelper.getDefaultCustomizers(project, file)
    val head = repository.currentRevision
    val state = repository.state
    val operationHead = readOperationHead(repository, state)
    val revisions = titlesByRoot.compute(repository.root) { _, cached ->
      cached?.takeIf { it.head == head && it.state == state && it.operationHead == operationHead }
      ?: RootTitles(head, state, operationHead, readTitleRevisions(repository))
    }!!.revisions
    return when (revisions) {
      is TitleRevisions.Merge -> createMergeTitles(repository, file, revisions)
      is TitleRevisions.Rebase -> createRebaseTitles(repository, file, revisions)
      is TitleRevisions.CherryPick -> createCherryPickTitles(repository, file, revisions)
      null -> GitMergeDialogCustomizerHelper.getDefaultCustomizers(project, file)
    }
  }

  /**
   * Reads the commit that the operation in the [state] applies, as git recorded it in MERGE_HEAD, REBASE_HEAD or CHERRY_PICK_HEAD.
   * Another operation from the same HEAD applies another commit. Returns null for no operation or when the file does not load.
   */
  private fun readOperationHead(repository: GitRepository, state: Repository.State): String? {
    val files = repository.repositoryFiles
    val operationHeadFile = when (state) {
      Repository.State.MERGING -> files.mergeHeadFile
      Repository.State.REBASING -> files.rebaseHeadFile
      Repository.State.GRAFTING -> files.cherryPickHead
      else -> return null
    }
    return DvcsUtil.tryLoadFileOrReturn(operationHeadFile, null, CharsetToolkit.UTF8)
  }

  /** Reads the revisions that the titles show for the operation in the [repository], or null when the titles show no operation. */
  private fun readTitleRevisions(repository: GitRepository): TitleRevisions? =
    when (repository.state) {
      Repository.State.MERGING -> readMergeTitleRevisions(repository)
      Repository.State.REBASING -> readRebaseTitleRevisions(repository)
      Repository.State.GRAFTING -> readCherryPickTitleRevisions(repository)
      else -> null
    }

  private fun readCherryPickTitleRevisions(repository: GitRepository): TitleRevisions.CherryPick? {
    val cherryPickHead = tryResolveRef(repository, CHERRY_PICK_HEAD) ?: return null
    val mergeBase = GitHistoryUtils.getMergeBase(
      repository.project,
      repository.root,
      CHERRY_PICK_HEAD,
      HEAD
    )?.rev ?: return null
    return TitleRevisions.CherryPick(cherryPickHead, mergeBase)
  }

  private fun createCherryPickTitles(
    repository: GitRepository,
    file: FilePath,
    revisions: TitleRevisions.CherryPick,
  ): DiffEditorTitleCustomizerList {
    val leftTitleCustomizer = getTitleWithCommitsRangeDetailsCustomizer(
      GitBundle.message("merge.dialog.diff.left.title.cherry.pick.label.text"),
      repository,
      file,
      Pair(revisions.mergeBase, HEAD)
    )
    val rightTitleCustomizer = getTitleWithCommitDetailsCustomizer(
      html("merge.dialog.diff.right.title.cherry.pick.label.text", revisions.cherryPickHead.toShortString()),
      repository,
      file,
      revisions.cherryPickHead.asString()
    )
    return GitMergeDialogCustomizerHelper.getCustomizers(project, file, leftTitleCustomizer, rightTitleCustomizer)
  }

  @NlsSafe
  private fun getFirstBranch(branches: Collection<String>): String = branches.first()

  private fun readMergeTitleRevisions(repository: GitRepository): TitleRevisions.Merge? {
    val currentBranchHash = getHead(repository) ?: return null
    val mergeRef = resolveMergeRef(repository) ?: return null
    val mergeBase = GitHistoryUtils.getMergeBase(
      repository.project,
      repository.root,
      currentBranchHash.asString(),
      mergeRef.hash.asString()
    )?.rev ?: return null
    return TitleRevisions.Merge(currentBranchHash, mergeRef, mergeBase)
  }

  private fun createMergeTitles(repository: GitRepository, file: FilePath, revisions: TitleRevisions.Merge): DiffEditorTitleCustomizerList {
    val currentBranchPresentable = repository.currentBranchName ?: revisions.currentBranchHash.toShortString()
    val leftTitleCustomizer = getTitleWithCommitsRangeDetailsCustomizer(
      html("merge.dialog.diff.title.changes.from.branch.label.text", text(currentBranchPresentable).bold()),
      repository,
      file,
      Pair(revisions.mergeBase, revisions.currentBranchHash.asString())
    )
    val rightTitleCustomizer = getTitleWithCommitsRangeDetailsCustomizer(
      html("merge.dialog.diff.title.changes.from.branch.label.text", text(revisions.mergeRef.presentable).bold()),
      repository,
      file,
      Pair(revisions.mergeBase, revisions.mergeRef.hash.asString())
    )
    return GitMergeDialogCustomizerHelper.getCustomizers(project, file, leftTitleCustomizer, rightTitleCustomizer)
  }

  private fun readRebaseTitleRevisions(repository: GitRepository): TitleRevisions.Rebase? {
    val currentBranchHash = getHead(repository) ?: return null
    val ontoRef = resolveRebaseOntoRef(repository) ?: return null
    val rebaseHead = tryResolveRef(repository, REBASE_HEAD) ?: return null
    val mergeBase = GitHistoryUtils.getMergeBase(
      repository.project,
      repository.root,
      REBASE_HEAD,
      ontoRef.hash.asString()
    )?.rev ?: return null
    return TitleRevisions.Rebase(currentBranchHash, ontoRef, rebaseHead, mergeBase)
  }

  private fun createRebaseTitles(
    repository: GitRepository,
    file: FilePath,
    revisions: TitleRevisions.Rebase,
  ): DiffEditorTitleCustomizerList {
    val rebasingBranchPresentable = repository.currentBranchName ?: revisions.currentBranchHash.toShortString()
    val leftTitle = html(
      "merge.dialog.diff.left.title.rebase.label.text",
      revisions.rebaseHead.toShortString(),
      text(rebasingBranchPresentable).bold()
    )
    val leftTitleCustomizer = getTitleWithCommitDetailsCustomizer(leftTitle, repository, file, revisions.rebaseHead.asString())
    val ontoRefName = revisions.ontoRef.refName
    val rightTitle =
      if (ontoRefName != null) {
        html("merge.dialog.diff.right.title.rebase.with.branch.label.text", text(ontoRefName).bold())
      }
      else {
        html("merge.dialog.diff.right.title.rebase.without.branch.label.text")
      }
    val rightTitleCustomizer = getTitleWithCommitsRangeDetailsCustomizer(rightTitle, repository, file, Pair(revisions.mergeBase, HEAD))
    return GitMergeDialogCustomizerHelper.getCustomizers(project, file, leftTitleCustomizer, rightTitleCustomizer)
  }

  private fun loadCherryPickCommitDetails(repository: GitRepository): CherryPickDetails? {
    val result = runCatching {
      GitLogUtil.collectMetadataForCommit(project, repository.root, CHERRY_PICK_HEAD)
    }.getOrHandleException {
      LOG.warn("Failed to load CHERRY_PICK_HEAD details for ${repository.root.name}", it)
    } ?: return null
    return CherryPickDetails(result.id.toShortString(), result.author.name, result.fullMessage)
  }

  private data class CherryPickDetails(@NlsSafe val shortHash: String, @NlsSafe val authorName: String, @NlsSafe val commitMessage: String)
}

@NlsContexts.Label
internal fun getDescriptionForRebase(
  repository: GitRepository?,
  @NlsSafe rebasingBranch: String?,
  @NlsSafe baseRefName: String?,
  baseHash: Hash?,
): String {
  val description = when {
    baseRefName != null -> GitBundle.message(
      "merge.dialog.description.rebase.with.onto.branch.label.text",
      (rebasingBranch != null).toInt(), text(rebasingBranch ?: "").bold(),
      text(baseRefName).bold(),
      (baseHash != null).toInt(), baseHash?.toShortString() ?: ""
    )
    baseHash != null -> GitBundle.message(
      "merge.dialog.description.rebase.with.hash.label.text",
      (rebasingBranch != null).toInt(), text(rebasingBranch ?: "").bold(),
      text(baseHash.toShortString()).bold()
    )
    else -> GitBundle.message(
      "merge.dialog.description.rebase.without.onto.info.label.text",
      (rebasingBranch != null).toInt(), text(rebasingBranch ?: "").bold()
    )
  }

  val conflictOnCommit =
    if (repository != null) GitLogUtil.collectMetadataForCommit(repository.project, repository.root, REBASE_HEAD)
    else null

  return if (conflictOnCommit == null) HtmlChunk.raw(description).toString()
  else appendCommitMessageToRebaseConflictDescription(description, conflictOnCommit)
}

private fun appendCommitMessageToRebaseConflictDescription(description: @Nls String, conflictOnCommit: VcsCommitMetadata): @NlsSafe String {
  val currentCommitDetails = GitBundle.message(
    "merge.dialog.description.rebase.conflict.current.commit",
    text(conflictOnCommit.id.toShortString()).code(),
    conflictOnCommit.author.name
  )

  return HtmlBuilder()
    .append(HtmlChunk.raw("$description. $currentCommitDetails"))
    .br()
    .append(CommitMessagePreview.asHtmlChunk(conflictOnCommit.fullMessage))
    .wrapWith(HtmlChunk.html())
    .toString()
}

internal fun getDefaultLeftPanelTitleForBranch(@NlsSafe branchName: String): String =
  html("merge.dialog.diff.left.title.default.branch.label.text", text(branchName).bold())

internal fun getDefaultRightPanelTitleForBranch(@NlsSafe branchName: String?, baseHash: Hash?): String =
  when {
    branchName != null -> html(
      "merge.dialog.diff.right.title.default.with.onto.branch.label.text",
      text(branchName).bold(),
      (baseHash != null).toInt(), baseHash?.toShortString() ?: ""
    )
    baseHash != null -> html(
      "merge.dialog.diff.right.title.default.with.hash.label.text",
      text(baseHash.toShortString()).bold()
    )
    else -> GitBundle.message("merge.dialog.diff.right.title.default.without.onto.info.label.text")
  }

@NlsSafe
private fun resolveMergeRefOrCherryPick(repository: GitRepository): String? {
  val mergeRef = resolveMergeRef(repository)
  if (mergeRef != null) return mergeRef.presentable

  val rebaseOntoRef = resolveRebaseOntoRef(repository)
  if (rebaseOntoRef != null) return rebaseOntoRef.presentable

  val cherryHead = tryResolveRef(repository, CHERRY_PICK_HEAD)
  if (cherryHead != null) return "cherry-pick"
  return null
}

@NlsSafe
internal fun getSingleMergeBranchName(roots: Collection<GitRepository>): String? = getMergeBranchNameSet(roots).singleOrNull()

private fun getMergeBranchNameSet(roots: Collection<GitRepository>): Set<@NlsSafe String> = roots.mapNotNull { repo ->
  resolveMergeRefOrCherryPick(repo)
}.toSet()

@NlsSafe
internal fun getSingleCurrentBranchName(roots: Collection<GitRepository>): String? = getCurrentBranchNameSet(roots).singleOrNull()

private fun getCurrentBranchNameSet(roots: Collection<GitRepository>): Set<@NlsSafe String> = roots.asSequence().mapNotNull { repo ->
  repo.currentBranchName ?: repo.currentRevision?.let { VcsLogUtil.getShortHash(it) }
}.toSet()

internal fun getTitleWithCommitDetailsCustomizer(
  @Nls title: String,
  repository: GitRepository,
  file: FilePath,
  @NlsSafe commit: String
) = DiffEditorTitleCustomizer {
  getTitleWithShowDetailsAction(title) {
    val panel = LoadingCommittedChangeListPanel(repository.project)

    val dlg = ChangeListViewerDialog(repository.project, panel)
    dlg.title = StringUtil.stripHtml(title, false)
    dlg.isModal = true

    ApplicationManager.getApplication().invokeLater(
      {
        panel.loadChangesInBackground {
          val changeList = GitChangeUtils.getRevisionChanges(repository.project, repository.root, commit, true, false, false)
          LoadingCommittedChangeListPanel.ChangelistData(changeList, file)
        }
      },
      ModalityState.stateForComponent(dlg.rootPane),
    )

    dlg.show()
  }
}

internal fun getTitleWithCommitsRangeDetailsCustomizer(
  @NlsContexts.Label title: String,
  repository: GitRepository,
  file: FilePath,
  range: Pair<@NlsSafe String, @NlsSafe String>
) = DiffEditorTitleCustomizer {
  getTitleWithShowDetailsAction(title) {
    val dlg = MergeConflictMultipleCommitInfoDialog(repository.project, repository.root, file, range)
    dlg.title = StringUtil.stripHtml(title, false)

    // Load the commits under the modal dialog's own modality (captured from its root pane), scheduled before
    // show() so it runs inside the dialog's modal event loop. Loading before the dialog is shown would publish
    // the result to the EDT under the outer modality, leaving it stuck behind the modal dialog until it closes
    // (the same trap that hangs the "Loading..." spinner in getTitleWithCommitDetailsCustomizer, IJPL-252584).
    ApplicationManager.getApplication().invokeLater(
      { dlg.loadCommits() },
      ModalityState.stateForComponent(dlg.rootPane),
    )

    dlg.show()
  }
}

internal fun getTitleWithShowDetailsAction(@Nls title: String, action: () -> Unit): JPanel =
  BorderLayoutPanel()
    .addToCenter(JBLabel(title).setCopyable(true).apply { foreground = DiffUtil.getDiffContentForeground() })
    .addToRight(ActionLink(GitBundle.message("merge.dialog.customizer.show.details.link.label")) { action() })
    .andTransparent()

private fun Boolean.toInt() = if (this) 1 else 0

private class MergeConflictMultipleCommitInfoDialog(
  private val project: Project,
  private val root: VirtualFile,
  private val file: FilePath,
  private val range: Pair<@NlsSafe String, @NlsSafe String>,
) : MultipleCommitInfoDialog(project, emptyList()) {
  private var filteredCommits: Set<VcsCommitMetadata> = emptySet()

  init {
    filterCommitsByConflictingFile()
  }

  fun loadCommits() {
    loadCommitsInBackground {
      val details = mutableListOf<VcsCommitMetadata>()
      val filtered = HashSet<VcsCommitMetadata>()
      readFullDetails(
        project,
        root,
        { commit ->
          val commitMetadata = VcsCommitMetadataImpl(
            commit.id, commit.parents, commit.commitTime, commit.root, commit.subject,
            commit.author, commit.fullMessage, commit.committer, commit.authorTime)
          if (commit.affectedPaths.contains(file)) {
            filtered.add(commitMetadata)
          }
          details.add(commitMetadata)
        },
        "${range.first}..${range.second}")
      // Set the filtered subset before returning; the list's active filter (see filterCommitsByConflictingFile)
      // reads this field when the base re-applies it after populating the list.
      filteredCommits = filtered
      details
    }
  }

  @Throws(VcsException::class)
  override fun loadChanges(commits: List<VcsCommitMetadata>): List<Change> {
    val changes = mutableListOf<Change>()
    readFullDetailsForHashes(project, root, commits.map { commit -> commit.id.asString() }, GitCommitRequirements.DEFAULT) { gitCommit ->
      changes.addAll(gitCommit.changes)
    }
    return CommittedChangesTreeBrowser.zipChanges(changes)
  }

  private fun filterCommitsByConflictingFile() {
    setFilter { commit -> filteredCommits.contains(commit) }
  }

  override fun createSouthAdditionalPanel(): JPanel {
    val checkbox = JBCheckBox(GitBundle.message("merge.dialog.customizer.filter.by.conflicted.file.checkbox"), true)
    checkbox.addItemListener {
      if (checkbox.isSelected) {
        filterCommitsByConflictingFile()
      }
      else {
        resetFilter()
      }
    }
    return BorderLayoutPanel().addToCenter(checkbox)
  }
}

/** The revisions that the titles of the merge viewer show for the operation in a root. */
private sealed interface TitleRevisions {
  /** A merge of the [mergeRef] into the [currentBranchHash], with their [mergeBase]. */
  class Merge(val currentBranchHash: Hash, val mergeRef: RefInfo, val mergeBase: String) : TitleRevisions

  /** A rebase of the [rebaseHead] onto the [ontoRef], with their [mergeBase]. The [currentBranchHash] is the HEAD. */
  class Rebase(val currentBranchHash: Hash, val ontoRef: RefInfo, val rebaseHead: Hash, val mergeBase: String) : TitleRevisions

  /** A cherry-pick of the [cherryPickHead], with its [mergeBase] with the HEAD. */
  class CherryPick(val cherryPickHead: Hash, val mergeBase: String) : TitleRevisions
}

/**
 * The [revisions] of the titles of a root, read while the repository had the [head] and the [state], and the operation applied the
 * [operationHead]. Null when the titles show no operation.
 */
private class RootTitles(val head: String?, val state: Repository.State, val operationHead: String?, val revisions: TitleRevisions?)

private object CommitMessagePreview {
  private const val MAX_LINES = 3

  fun asHtmlChunk(commitMessage: @NlsSafe String): HtmlChunk.Element =
    HtmlChunk.text(trimMessage(commitMessage)).code()

  private fun trimMessage(commitMessage: @NlsSafe String): @NlsSafe String {
    val lines = commitMessage.lines()
    return if (lines.size <= MAX_LINES) commitMessage
    else lines.take(MAX_LINES).dropLastWhile { it.isBlank() }.joinToString("\n") + StringUtil.THREE_DOTS
  }
}