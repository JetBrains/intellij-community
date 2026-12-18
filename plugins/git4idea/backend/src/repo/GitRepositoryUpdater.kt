// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.repo

import com.intellij.dvcs.DvcsUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.progress.util.BackgroundTaskUtil
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vcs.VcsException
import com.intellij.openapi.vcs.changes.VcsDirtyScopeManager
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.WatchRoots
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import com.intellij.util.CommonProcessors
import com.intellij.util.containers.ContainerUtil
import com.intellij.vcsUtil.VcsUtil
import com.intellij.vfs.AsyncVfsEventsListener
import com.intellij.vfs.AsyncVfsEventsPostProcessor
import git4idea.GitLocalBranch
import git4idea.commands.Git
import git4idea.commands.GitCommand
import git4idea.commands.GitLineHandler
import git4idea.index.vfs.GitIndexFileSystemRefresher.Companion.refreshRoots
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.nio.file.InvalidPathException
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

/**
 * Listens to .git service files changes and updates [GitRepository] when needed.
 */
internal class GitRepositoryUpdater(
  private val repository: GitRepository,
  private val repositoryFiles: GitRepositoryFiles
) : Disposable, AsyncVfsEventsListener {
  private val rootDirs: Collection<VirtualFile> = repositoryFiles.rootDirs
  private val remotesDir: VirtualFile?
  private val headsDir: VirtualFile?
  private val tagsDir: VirtualFile?
  private val reftableDir: VirtualFile?
  private val watchRoots: List<WatchRoots.Token> = rootDirs.map { WatchRoots.getInstance().watch(it.path, true) }
  private val lastReftableInfo = AtomicReference(HeadInfo(repository.info))

  init {
    visitSubDirsInVfs()
    headsDir = VcsUtil.getVirtualFile(repositoryFiles.refsHeadsFile)
    remotesDir = VcsUtil.getVirtualFile(repositoryFiles.refsRemotesFile)
    tagsDir = VcsUtil.getVirtualFile(repositoryFiles.refsTagsFile)
    reftableDir = VcsUtil.getVirtualFile(repositoryFiles.reftableFile)
  }

  fun installListeners() {
    Disposer.register(repository, this)
    AsyncVfsEventsPostProcessor.getInstance().addListener(this, repository.coroutineScope)
  }

  override fun dispose() {
    watchRoots.forEach { it.close() }
  }

  override suspend fun filesChanged(events: List<VFileEvent>) {
    val currentBranch = repository.currentBranch

    // which files in .git were changed
    var configChanged = false
    var indexChanged = false
    var headChanged = false
    var headMoved = false
    var branchFileChanged = false
    var currentBranchChanged = false
    var packedRefsChanged = false
    var rebaseFileChanged = false
    var mergeFileChanged = false
    var externallyCommitted = false
    var tagChanged = false
    var reftableChanged = false
    var worktreeReftableChanged = false
    var gitignoreChanged = false
    var worktreesChanged = false

    val excludesCandidates = mutableSetOf<String>()
    val toReloadVfs = HashSet<VirtualFile>()
    for (event in events) {
      coroutineContext.ensureActive()

      val filePath = event.path
      if (isRootDirChange(event)) {
        when {
          repositoryFiles.isConfigFile(filePath) -> {
            configChanged = true
          }
          repositoryFiles.isIndexFile(filePath) -> {
            indexChanged = true
          }
          repositoryFiles.isHeadFile(filePath) -> {
            headChanged = true
          }
          repositoryFiles.isOrigHeadFile(filePath) -> {
            headMoved = true
          }
          repositoryFiles.isBranchFile(filePath) -> {
            // it is also possible, that a local branch with complex name ("folder/branch") was created => the folder also to be watched.
            branchFileChanged = true
            headsDir?.let { toReloadVfs.add(it) }

            if (currentBranch != null && repositoryFiles.isBranchFile(filePath, currentBranch.fullName)) {
              currentBranchChanged = true
            }
          }
          repositoryFiles.isRemoteBranchFile(filePath) -> {
            // it is possible that a branch from a new remote was fetch => we need to add a new remote folder to the VFS
            branchFileChanged = true
            ContainerUtil.addIfNotNull(toReloadVfs, remotesDir)
          }
          repositoryFiles.isPackedRefs(filePath) -> {
            packedRefsChanged = true
          }
          repositoryFiles.isRebaseFile(filePath) -> {
            rebaseFileChanged = true
          }
          repositoryFiles.isMergeFile(filePath) -> {
            mergeFileChanged = true
          }
          repositoryFiles.isCommitMessageFile(filePath) -> {
            externallyCommitted = true
          }
          repositoryFiles.isTagFile(filePath) -> {
            tagChanged = true
            ContainerUtil.addIfNotNull(toReloadVfs, tagsDir)
          }
          repositoryFiles.isReftableFile(filePath) -> {
            reftableChanged = true
            ContainerUtil.addIfNotNull(toReloadVfs, reftableDir)
          }
          repositoryFiles.isWorktreeReftableFile(filePath) -> {
            worktreeReftableChanged = true
            worktreesChanged = true
          }
          repositoryFiles.isExclude(filePath) -> {
            // TODO watch file stored in `core.excludesfile`
            gitignoreChanged = true
          }
          repositoryFiles.isWorktreeDirectory(filePath) -> {
            worktreesChanged = true
          }
        }
      }
      else if (!gitignoreChanged && event.fileSystem == repository.root.fileSystem && affectsIgnoreRules(event, excludesCandidates)) {
        gitignoreChanged = true
      }
    }

    coroutineContext.ensureActive()

    for (dir in toReloadVfs) {
      VfsUtilCore.processFilesRecursively(dir, CommonProcessors.alwaysTrue())
    }

    if (headChanged || configChanged || branchFileChanged || packedRefsChanged || reftableChanged || worktreeReftableChanged ||
        rebaseFileChanged || mergeFileChanged) {
      repository.update()
    }
    // A reftable keeps HEAD and the branches, so no file of HEAD or of the current branch changes.
    val headMovedInReftable = if (reftableChanged || worktreeReftableChanged) {
      val currentInfo = HeadInfo(repository.info)
      currentInfo != lastReftableInfo.getAndSet(currentInfo)
    }
    else {
      false
    }
    if (tagChanged || packedRefsChanged || reftableChanged) {
      repository.tagsHolder.scheduleReload()
      BackgroundTaskUtil.syncPublisher(repository.project, GitRepository.GIT_REPO_CHANGE).repositoryChanged(repository)
    }
    if (configChanged) {
      GitProjectConfigurationCache.getInstance(repository.project).clearForRepo(repository)
      BackgroundTaskUtil.syncPublisher(repository.project, GitConfigListener.TOPIC).notifyConfigChanged(repository)
    }
    if (indexChanged || externallyCommitted || headMoved || headChanged || currentBranchChanged || headMovedInReftable ||
        gitignoreChanged) {
      invalidateIgnoreState()
    }
    else if (excludesCandidates.isNotEmpty()) {
      repository.coroutineScope.launch(excludesDispatcher) {
        val excludes = readExcludesFile() ?: return@launch
        coroutineContext.ensureActive()
        if (excludesCandidates.any { FileUtil.pathsEqual(it, excludes) }) invalidateIgnoreState()
      }
    }
    if (indexChanged) {
      refreshRoots(repository.project, listOf(repository.root))
    }
    if (worktreesChanged) {
      repository.workingTreeHolder.scheduleReload()
    }
  }

  private fun invalidateIgnoreState() {
    VcsDirtyScopeManager.getInstance(repository.project).rootDirty(repository.root)
    repository.untrackedFilesHolder.invalidate()
    repository.resolvedConflictsFilesHolder.invalidate()
  }

  private fun readExcludesFile(): String? {
    val root = repository.root
    val handler = GitLineHandler(repository.project, root, GitCommand.CONFIG)
    handler.setEnableInteractiveCallbacks(false)
    handler.setSilent(true)
    handler.addParameters("--null", "--path", "--get", "core.excludesFile")
    try {
      val result = Git.getInstance().runCommand(handler)
      val path = result.getOutputOrThrow(1).substringBefore('\u0000')
      if (result.exitCode != 0 || path.isEmpty()) return null
      val workingDir = root.toNioPath()
      val converted = handler.executable.convertFilePathBack(path, workingDir)
      return workingDir.resolve(converted).normalize().toString()
    }
    catch (_: VcsException) {
      return null
    }
    catch (_: InvalidPathException) {
      return null
    }
  }

  private fun affectsIgnoreRules(event: VFileEvent, excludesCandidates: MutableSet<String>): Boolean {
    fun isIgnoreFile(path: String): Boolean {
      if (!path.endsWith(GitRepositoryFiles.GITIGNORE)) return false
      val root = repository.root
      val owner = GitRepositoryManager.getInstance(repository.project).getRepositoryForFileQuick(VcsUtil.getFilePath(path, false))
      if (owner != null && owner.root != root) return false
      if (path.endsWith("/${GitRepositoryFiles.GITIGNORE}") && FileUtil.isAncestor(root.path, path, true)) return true
      excludesCandidates.add(path)
      return false
    }

    return when (event) {
      is VFileMoveEvent -> isIgnoreFile(event.oldPath) || isIgnoreFile(event.newPath)
      is VFilePropertyChangeEvent -> event.isRename && (isIgnoreFile(event.oldPath) || isIgnoreFile(event.newPath))
      else -> isIgnoreFile(event.path)
    }
  }

  private fun isRootDirChange(event: VFileEvent): Boolean {
    // can't do fast check, fallback to paths matching
    val file = event.file ?: return true
    return rootDirs.any { VfsUtilCore.isAncestor(it, file, false) }
  }

  private fun visitSubDirsInVfs() {
    for (rootDir in repositoryFiles.rootDirs) {
      rootDir.children
    }

    for (path in repositoryFiles.pathsToWatch) {
      DvcsUtil.ensureAllChildrenInVfs(StandardFileSystems.local().refreshAndFindFileByPath(path))
    }
  }

  /**
   * The current revision and the current branch of a [GitRepoInfo], without its branch maps.
   */
  private data class HeadInfo(val currentRevision: String?, val currentBranch: GitLocalBranch?) {
    constructor(info: GitRepoInfo) : this(info.currentRevision, info.currentBranch)
  }

  private companion object {
    val excludesDispatcher = Dispatchers.IO.limitedParallelism(4)
  }
}
