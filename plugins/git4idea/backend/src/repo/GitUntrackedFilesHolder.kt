// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.repo

import com.intellij.dvcs.ignore.IgnoredToExcludedSynchronizer
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.checkCanceled
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.progress.util.BackgroundTaskUtil
import com.intellij.openapi.project.InitialVfsRefreshService
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vcs.FilePath
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vcs.VcsException
import com.intellij.openapi.vcs.changes.ChangeListManagerImpl
import com.intellij.openapi.vcs.changes.VcsManagedFilesHolder
import com.intellij.openapi.vcs.util.paths.RecursiveFilePathSet
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.util.coroutines.childScope
import com.intellij.platform.vcs.impl.shared.SingleTaskRunner
import com.intellij.util.execution.ParametersListUtil
import com.intellij.vcsUtil.VcsFileUtil
import com.intellij.vcsUtil.VcsUtil
import git4idea.GitContentRevision
import git4idea.GitRefreshUsageCollector.logUntrackedRefresh
import git4idea.commands.Git
import git4idea.commands.GitCommand
import git4idea.commands.GitLineHandler
import git4idea.config.GitExecutableManager
import git4idea.config.GitVersionSpecialty
import git4idea.ignore.GitRepositoryIgnoredFilesHolder
import git4idea.index.LightFileStatus.StatusRecord
import git4idea.index.NUL
import git4idea.index.createStatusHandler
import git4idea.index.isIgnored
import git4idea.index.isUntracked
import git4idea.index.runStatus
import git4idea.status.GitRefreshListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.NonNls
import org.jetbrains.annotations.TestOnly
import java.nio.file.Files
import java.util.concurrent.CancellationException
import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.milliseconds

private val LOG = Logger.getInstance(GitUntrackedFilesHolder::class.java)

class GitUntrackedFilesHolder internal constructor(
  parentCs: CoroutineScope,
  private val repository: GitRepository,
) {
  private val cs = parentCs.childScope(javaClass.name)

  private val project: Project = repository.getProject()
  private val repoRoot: VirtualFile = repository.getRoot()

  private val dirtyFiles = HashSet<FilePath>()
  @Volatile
  private var isEverythingDirty = true

  @Volatile
  var isInUpdateMode: Boolean = false
    private set

  private val untrackedFiles: CopyOnWriteFilePathSet = CopyOnWriteFilePathSet(repoRoot.isCaseSensitive)
  val untrackedFilePaths: Collection<FilePath> get() = untrackedFiles.toSet()

  private val _ignoredFilesHolder = MyGitRepositoryIgnoredFilesHolder()
  val ignoredFilesHolder: GitRepositoryIgnoredFilesHolder get() = _ignoredFilesHolder

  private val updateRunner: SingleTaskRunner
  private val LOCK = Any()

  @get:ApiStatus.Internal
  val isInitialized: Boolean
    get() = untrackedFiles.initialized

  init {
    updateRunner = SingleTaskRunner.delayedTaskRunner(cs, 500.milliseconds, ::update)
    cs.launch(start = CoroutineStart.UNDISPATCHED) {
      try {
        project.serviceAsync<InitialVfsRefreshService>().awaitInitialVfsRefreshFinished()
        updateRunner.start()
        scheduleUpdate()
        awaitCancellation()
      }
      finally {
        clear()
      }
    }
  }

  private fun clear() {
    synchronized(LOCK) {
      untrackedFiles.clear()
      _ignoredFilesHolder.clear()
      dirtyFiles.clear()
    }
  }

  /**
   * Adds the file to the list of untracked.
   */
  fun addUntracked(file: FilePath) {
    addUntracked(listOf(file))
  }

  /**
   * Adds several files to the list of untracked.
   */
  fun addUntracked(files: Collection<FilePath>) {
    synchronized(LOCK) {
      if (untrackedFiles.initialized) {
        untrackedFiles.add(files)
      }
      if (!isEverythingDirty) dirtyFiles.addAll(files)
    }
    ChangeListManagerImpl.getInstanceImpl(project).notifyUnchangedFileStatusChanged()
    scheduleUpdate()
  }

  /**
   * Removes several files from untracked.
   */
  fun removeUntracked(files: Collection<FilePath>) {
    synchronized(LOCK) {
      if (untrackedFiles.initialized) {
        untrackedFiles.remove(files)
      }
      if (!isEverythingDirty) dirtyFiles.addAll(files)
    }
    ChangeListManagerImpl.getInstanceImpl(project).notifyUnchangedFileStatusChanged()
    scheduleUpdate()
  }

  /**
   * Marks files as possibly untracked to be checked on the next [.update] call.
   *
   * @param files files that are possibly untracked.
   */
  fun markPossiblyUntracked(files: Collection<FilePath>) {
    synchronized(LOCK) {
      if (isEverythingDirty) return
      val ignoredFiles = _ignoredFilesHolder.ignoredFiles
      for (filePath in files) {
        if (ignoredFiles.containsExplicitly(filePath) || !ignoredFiles.hasAncestor(filePath)) {
          dirtyFiles.add(filePath)
        }
      }
    }
    scheduleUpdate()
  }

  fun invalidate() {
    synchronized(LOCK) {
      isEverythingDirty = true
      dirtyFiles.clear()
    }
    scheduleUpdate()
  }

  @Throws(VcsException::class)
  fun retrieveUntrackedFilePaths(): Collection<FilePath> {
    runBlockingMaybeCancellable {
      updateRunner.awaitNotBusy()
    }
    return untrackedFilePaths
  }

  fun containsUntrackedFile(filePath: FilePath): Boolean {
    return untrackedFiles.hasAncestor(filePath)
  }

  private val isDirty: Boolean
    get() = synchronized(LOCK) {
      isEverythingDirty || !dirtyFiles.isEmpty()
    }

  private fun scheduleUpdate() {
    synchronized(LOCK) {
      if (!isDirty) return
      isInUpdateMode = true
    }
    BackgroundTaskUtil.syncPublisher(project, VcsManagedFilesHolder.TOPIC).updatingModeChanged()
    updateRunner.request()
  }

  private suspend fun update() {
    // do not cancel the processing on failure
    try {
      doUpdate()
    }
    catch (@Suppress("IncorrectCancellationExceptionHandling") _: CancellationException) {
      checkCanceled()
    }
    catch (e: Exception) {
      LOG.error("Update failed", e)
    }
  }

  /**
   * Queries Git to check the status of [dirtyFiles] and moves them to [untrackedFiles].
   */
  private suspend fun doUpdate() {
    val dirtyScope = acquireDirt()
    if (dirtyScope == null) {
      BackgroundTaskUtil.syncPublisher(project, VcsManagedFilesHolder.TOPIC).updatingModeChanged()
      return
    }

    BackgroundTaskUtil.syncPublisher(project, GitRefreshListener.TOPIC).progressStarted()
    try {
      val activity = logUntrackedRefresh(project, dirtyScope == DirtyScope.Everything)
      val (untracked, ignored, folder) = refreshFiles(dirtyScope)
      activity.finished()

      val filteredUntracked = removePathsUnderOtherRoots(untracked, "unversioned")
      val filteredIgnored = removePathsUnderOtherRoots(ignored, "ignored")
      val newUntracked = filteredUntracked.filterNot(untrackedFiles::containsExplicitly)

      val refreshedScope = if (folder == null) dirtyScope else DirtyScope.Files(listOf(folder))
      val (oldIgnored, newIgnored) = applyRefreshResult(filteredUntracked, filteredIgnored, refreshedScope)

      BackgroundTaskUtil.syncPublisher(project, GitRefreshListener.TOPIC).repositoryUpdated(repository)
      BackgroundTaskUtil.syncPublisher(project, VcsManagedFilesHolder.TOPIC).updatingModeChanged()
      ChangeListManagerImpl.getInstanceImpl(project).notifyUnchangedFileStatusChanged()

      project.service<IgnoredToExcludedSynchronizer>().onIgnoredFilesUpdate(newIgnored, oldIgnored)
      loadIntoVfs(newUntracked)
    }
    finally {
      BackgroundTaskUtil.syncPublisher(project, GitRefreshListener.TOPIC).progressStopped()
    }
  }

  /**
   * Loads into the VFS each file of [files] that the VFS does not know, without a refresh of its siblings.
   *
   * The holder learns of a deleted file only from a VFS event, and the VFS sends no event for a file that it never saw.
   * A refresh of the whole root also finds a file that appeared after the last refresh of the VFS. Without the load, such
   * a file stays untracked after its deletion. A file that is gone before the load is checked again by Git.
   *
   * The load runs apart from the update, because a synchronous VFS refresh waits for a write action, and a caller of
   * [retrieveUntrackedFilePaths] can wait for the update under a read action.
   */
  private fun loadIntoVfs(files: Collection<FilePath>) {
    if (files.isEmpty()) return
    val fileSystem = repoRoot.fileSystem as? LocalFileSystem ?: return
    val unknown = files.filter { fileSystem.findFileByPathIfCached(it.path) == null }
    if (unknown.isEmpty()) return
    cs.launch(Dispatchers.IO) {
      LOG.debug { "Loading into the VFS ${unknown.size} untracked files that it does not know" }
      fileSystem.refreshNioFiles(unknown.map { it.ioFile.toPath() }, /* async = */ false, /* recursive = */ false, null)
      val gone = unknown.filter { fileSystem.findFileByPathIfCached(it.path) == null }
      if (gone.isNotEmpty()) markPossiblyUntracked(gone)
    }
  }

  private fun acquireDirt(): DirtyScope? {
    return synchronized(LOCK) {
      try {
        when {
          isEverythingDirty || dirtyFiles.contains(VcsUtil.getFilePath(repoRoot)) -> {
            DirtyScope.Everything
          }
          dirtyFiles.isNotEmpty() -> {
            DirtyScope.Files(dirtyFiles.toList())
          }
          else -> {
            isInUpdateMode = false
            null
          }
        }
      }
      finally {
        dirtyFiles.clear()
        isEverythingDirty = false
      }
    }
  }

  private fun applyRefreshResult(
    untracked: Set<FilePath>,
    ignored: Set<FilePath>,
    dirtyScope: DirtyScope,
  ): UpdatedValue<Set<FilePath>> {
    synchronized(LOCK) {
      val oldIgnored = _ignoredFilesHolder.ignoredFilePaths

      val caseSensitive = repoRoot.isCaseSensitive
      val newIgnored = RecursiveFilePathSet(caseSensitive)
      val newUntracked = RecursiveFilePathSet(caseSensitive)

      when (dirtyScope) {
        DirtyScope.Everything -> {
          newUntracked.addAll(untracked)
          newIgnored.addAll(ignored)
        }
        is DirtyScope.Files -> {
          val dirtyFiles = RecursiveFilePathSet(caseSensitive).apply {
            addAll(dirtyScope.files)
          }
          val untrackedSet = untrackedFiles.toSet()
          untrackedSet.removeIf { dirtyFiles.hasAncestor(it) }
          untrackedSet.addAll(untracked)
          newUntracked.addAll(untrackedSet)

          for (filePath in oldIgnored) {
            if (!dirtyFiles.hasAncestor(filePath)) {
              newIgnored.add(filePath)
            }
          }
          for (filePath in ignored) {
            if (!newIgnored.hasAncestor(filePath)) { // prevent storing both parent and child directories
              newIgnored.add(filePath)
            }
          }
        }
      }

      _ignoredFilesHolder.ignoredFiles.set(newIgnored)
      untrackedFiles.set(newUntracked)
      isInUpdateMode = isDirty
      return UpdatedValue(oldIgnored, _ignoredFilesHolder.ignoredFilePaths)
    }
  }

  /**
   * @see git4idea.status.GitStagingAreaHolder.removeUnwantedRecords
   */
  private fun removePathsUnderOtherRoots(untrackedFiles: Collection<FilePath>, type: @NonNls String?): Set<FilePath> {
    val vcsManager = ProjectLevelVcsManager.getInstance(project)

    var removedFiles = 0
    val maxFilesToReport = 10

    val filtered = untrackedFiles.filterTo(mutableSetOf()) { filePath ->
      val root = vcsManager.getVcsRootFor(filePath)
      val sameRoot = root == repoRoot

      if (!sameRoot) {
        removedFiles++
        if (removedFiles < maxFilesToReport) {
          LOG.debug(String.format("Ignoring %s file under another root: %s; root: %s; mapped root: %s",
                                  type, filePath.presentableUrl, repoRoot.presentableUrl, root?.presentableUrl ?: "null"))
        }
      }

      sameRoot
    }

    if (removedFiles >= maxFilesToReport) {
      LOG.debug(String.format("Ignoring %s files under another root: %s files total", type, removedFiles))
    }
    return filtered
  }


  private suspend fun refreshFiles(dirtyScope: DirtyScope): GitUntrackedRefreshResult {
    try {
      val withIgnored = AdvancedSettings.getBoolean("vcs.process.ignored")
      return withContext(Dispatchers.IO) {
        val dirtyFiles = when (dirtyScope) {
          DirtyScope.Everything -> emptyList()
          is DirtyScope.Files -> dirtyScope.files
        }
        coroutineToIndicator {
          readStatus(dirtyFiles, withIgnored)
        }
      }
    }
    catch (e: VcsException) {
      LOG.warn(e)
      return GitUntrackedRefreshResult()
    }
  }

  private fun readStatus(files: List<FilePath>, withIgnored: Boolean): GitUntrackedRefreshResult {
    val handler = untrackedStatusHandler(repository, files, withIgnored)
    if (!handler.isLargeCommandLine()) return readStatus(handler)

    // GitUtil.createHandlerWithPaths would discard every path here. Try a narrower query first.
    // Prefer one scoped status for generated files in the same directory, even if they fit in several batches.
    val parent = files.firstOrNull()?.parentPath
    val sameParent = parent != null && files.all { it.parentPath == parent }
    if (!sameParent) readUntrackedBatch(repository, files, withIgnored)?.let { return it }
    val folder = untrackedStatusFolder(repository, files)
    if (folder != null) {
      val scoped = untrackedStatusHandler(repository, listOf(folder), withIgnored)
      if (!scoped.isLargeCommandLine()) return readStatus(scoped).copy(folder = folder)
    }
    if (sameParent) readUntrackedBatch(repository, files, withIgnored)?.let { return it }
    return readStatus(untrackedStatusHandler(repository, emptyList(), withIgnored))
  }

  private fun readStatus(handler: GitLineHandler): GitUntrackedRefreshResult {
    val statuses = runStatus(handler)
    val untracked = HashSet<FilePath>()
    val ignored = HashSet<FilePath>()
    for (status in statuses) {
      if (isUntracked(status.index)) untracked.add(getFilePath(repoRoot, status))
      if (isIgnored(status.index)) ignored.add(getFilePath(repoRoot, status))
    }
    return GitUntrackedRefreshResult(untracked, ignored)
  }

  private inner class MyGitRepositoryIgnoredFilesHolder : GitRepositoryIgnoredFilesHolder() {
    val ignoredFiles = CopyOnWriteFilePathSet(repoRoot.isCaseSensitive)

    override val initialized: Boolean
      get() = ignoredFiles.initialized

    override val ignoredFilePaths: Set<FilePath>
      get() = ignoredFiles.toSet()

    override fun isInUpdateMode(): Boolean {
      return this@GitUntrackedFilesHolder.isInUpdateMode
    }

    override fun containsFile(file: FilePath): Boolean {
      return ignoredFiles.hasAncestor(file)
    }

    override fun removeIgnoredFiles(filePaths: Collection<FilePath>) {
      synchronized(LOCK) {
        if (ignoredFiles.initialized) {
          ignoredFiles.remove(filePaths)
        }
        if (!isEverythingDirty) {
          // break parent ignored directory into separate ignored files
          if (filePaths.any { ignoredFiles.hasAncestor(it) }) {
            isEverythingDirty = true
          }
          else {
            dirtyFiles.addAll(filePaths)
          }
        }
      }
      ChangeListManagerImpl.getInstanceImpl(project).notifyUnchangedFileStatusChanged()
    }

    fun clear() {
      ignoredFiles.clear()
    }
  }

  @ApiStatus.Internal
  @TestOnly
  suspend fun awaitNotBusy() {
    withTimeout(WAITING_TIMEOUT_MS.milliseconds) {
      updateRunner.awaitNotBusy()
    }
  }

  companion object {
    private const val WAITING_TIMEOUT_MS = 10000

    private fun getFilePath(root: VirtualFile, status: StatusRecord): FilePath {
      val path = status.path
      return GitContentRevision.createPath(root, path, path.endsWith("/"))
    }
  }
}

private sealed interface DirtyScope {
  class Files(val files: List<FilePath>) : DirtyScope
  object Everything : DirtyScope
}

internal data class GitUntrackedRefreshResult(
  val untracked: Set<FilePath> = emptySet(),
  val ignored: Set<FilePath> = emptySet(),
  val folder: FilePath? = null,
) {
  // A file can turn into a directory or change its ignore state between the two commands.
  internal fun isConsistentWith(files: List<FilePath>, caseSensitive: Boolean): Boolean {
    val requested = RecursiveFilePathSet(caseSensitive).apply { addAll(files) }
    val excluded = RecursiveFilePathSet(caseSensitive).apply { addAll(ignored) }
    if (untracked.any { it.isDirectory || !requested.containsExplicitly(it) || excluded.hasAncestor(it) }) return false
    return ignored.all { path ->
      if (path.isDirectory) {
        // An ignored directory can stand in for a requested child even after deletion.
        files.any { FileUtil.startsWith(it.path, path.path, caseSensitive, true) }
      }
      else requested.containsExplicitly(path)
    }
  }
}

private data class UpdatedValue<T>(val old: T, val new: T)

// Git 2.27 can also match .gitignore when the pathspec is just ".git".
private const val ROOT_ANCHOR = ".git/HEAD"
// Each batch reads the index once per pass. Bound the number of reads, regardless of path count.
private const val MAX_BATCHES = 4
private const val UNIX_COMMAND_BYTES = 128 * 1024

internal fun untrackedStatusHandler(repository: GitRepository, files: List<FilePath>, withIgnored: Boolean): GitLineHandler {
  val handler = createStatusHandler(repository.project, repository.root,
                                    withRenames = false, withUntracked = true, withIgnored = withIgnored)
  handler.endOptions()
  handler.addRelativePaths(files)
  return handler
}

// Only called when the original status command exceeds the platform limit.
internal fun readUntrackedBatch(repository: GitRepository, files: List<FilePath>, withIgnored: Boolean): GitUntrackedRefreshResult? {
  if (files.size < 2) return null
  val root = repository.root
  val project = repository.project
  val executable = GitExecutableManager.getInstance().getExecutable(project, root.toNioPath())
  if (!executable.isLocal) return null
  if (withIgnored && !GitVersionSpecialty.LS_FILES_REPORTS_NESTED_IGNORED_FILES.existsIn(project, executable)) return null

  val batches = untrackedBatches(repository, files, withIgnored) ?: return null
  val untracked = HashSet<FilePath>()
  val ignored = HashSet<FilePath>()
  try {
    val git = Git.getInstance()
    fun collect(paths: List<String>, ignoredOnly: Boolean) {
      val handler = UntrackedCommand(repository, ignoredOnly)
      handler.addParameters(paths)
      if (ignoredOnly) {
        // Keep the common prefix at the root so Git can report ignored ancestors above it.
        val firstDirectory = paths.first().substringBefore('/') + "/"
        if (paths.all { it.startsWith(firstDirectory) }) handler.addParameters(ROOT_ANCHOR)
      }
      val output = git.runCommand(handler).getOutputOrThrow()
      val target = if (ignoredOnly) ignored else untracked
      for (path in output.splitToSequence(NUL)) {
        ProgressManager.checkCanceled()
        if (path.isNotEmpty()) target.add(GitContentRevision.createPath(root, path, path.endsWith("/")))
      }
    }
    for (paths in batches) {
      collect(paths, ignoredOnly = false)
      if (withIgnored) collect(paths, ignoredOnly = true)
    }
  }
  catch (e: VcsException) {
    LOG.debug("Retrying partial refresh with git status", e)
    return null
  }
  return GitUntrackedRefreshResult(untracked, ignored).takeIf { it.isConsistentWith(files, root.isCaseSensitive) }
}

// A directory query must replace the same subtree that Git reads.
internal fun untrackedStatusFolder(repository: GitRepository, files: List<FilePath>): FilePath? {
  if (files.size < 2) return null
  val root = repository.root
  if (!root.isInLocalFileSystem) return null
  val base = root.toNioPath()
  if (!GitExecutableManager.getInstance().getExecutable(repository.project, base).isLocal) return null

  var folder = files.first().ioFile.toPath().parent ?: return null
  for (file in files) {
    val path = file.ioFile.toPath()
    if (file.isDirectory || !path.startsWith(base) || path != path.normalize()) return null
    while (!path.startsWith(folder)) folder = folder.parent ?: return null
    if (folder.nameCount < base.nameCount + 2) return null
  }
  val relative = base.relativize(folder).joinToString("/")
  if (!isLiteralGitPath(relative)) return null
  var current = folder
  while (current != base) {
    if (Files.isSymbolicLink(current) || Files.exists(current.resolve(".git"))) return null
    current = current.parent
  }
  val roots = ProjectLevelVcsManager.getInstance(repository.project).allVcsRoots
  if (roots.any { it.path.isInLocalFileSystem && it.path.toNioPath().startsWith(folder) }) return null
  return VcsUtil.getFilePath(folder, true)
}

// The directory fallback uses ordinary status without literal pathspecs.
// A colon can introduce pathspec magic. Glob characters and escapes can change the match.
// A replacement character can indicate that decoding lost part of a file name.
private fun isLiteralGitPath(path: String): Boolean = path.isNotEmpty() && path.none {
  when (it) {
    ':', '*', '?', '[', '\\', '\uFFFD' -> true
    else -> false
  }
}

private class UntrackedCommand(repository: GitRepository, ignoredOnly: Boolean) :
  GitLineHandler(repository.project, repository.root, GitCommand.LS_FILES) {
  init {
    setSilent(true)
    addCustomEnvironmentVariable("GIT_LITERAL_PATHSPECS", "1")
    addParameters("--others", "--exclude-standard", "-z")
    if (ignoredOnly) addParameters("--ignored", "--directory")
    endOptions()
  }

  fun remainingSpace(): Int = if (SystemInfo.isMac || SystemInfo.isLinux) {
    UNIX_COMMAND_BYTES - myCommandLine.getCommandLineList(null).sumOf { it.toByteArray().size + 1 }
  }
  else {
    VcsFileUtil.FILE_PATH_LIMIT - myCommandLine.commandLineString.length
  }
}

private fun untrackedBatches(repository: GitRepository, files: List<FilePath>, withIgnored: Boolean): List<List<String>>? {
  val root = repository.root
  // Size the longer pass including its optional anchor. Unix argv uses NUL-terminated UTF-8 strings.
  val command = UntrackedCommand(repository, ignoredOnly = withIgnored)
  if (withIgnored) command.addParameters(ROOT_ANCHOR)
  val budget = command.remainingSpace()
  val relativeStart = root.path.length + if (root.path.endsWith('/')) 0 else 1
  val result = mutableListOf<List<String>>()
  var batch = mutableListOf<String>()
  var size = 0
  for (file in files) {
    if (file.isDirectory || !FileUtil.startsWith(file.path, root.path, root.isCaseSensitive, true)) return null
    val path = file.path.substring(relativeStart)
    if (path.isEmpty() || '\uFFFD' in path) return null
    val cost = if (SystemInfo.isMac || SystemInfo.isLinux) path.toByteArray().size + 1
               else ParametersListUtil.escape(path).length + 1
    if (cost > budget) return null
    if (size + cost > budget) {
      result.add(batch)
      if (result.size == MAX_BATCHES) return null
      batch = mutableListOf()
      size = 0
    }
    batch.add(path)
    size += cost
  }
  result.add(batch)
  return result
}
