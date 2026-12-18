// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.repo

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vcs.FilePath
import com.intellij.openapi.vcs.VcsException
import com.intellij.openapi.vcs.util.paths.RecursiveFilePathSet
import git4idea.GitContentRevision
import git4idea.commands.Git
import git4idea.commands.GitCommand
import git4idea.commands.GitLineHandler
import git4idea.commands.commandArgumentSize
import git4idea.commands.remainingCommandLineSpace
import git4idea.config.GitExecutableManager
import git4idea.config.GitVersionSpecialty
import git4idea.index.NUL

private const val REPLACEMENT_CHARACTER = '\uFFFD'
private const val ROOT_ANCHOR = ".git/HEAD"
// Each pass reads the index again. Limit the number of passes on large changes.
private const val MAX_BATCHES = 4

internal data class GitUntrackedRefreshResult(
  val untracked: Set<FilePath> = emptySet(),
  val ignored: Set<FilePath> = emptySet(),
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

/**
 * When the status command is too long, keep the requested paths and skip the comparison of tracked files.
 * The holder replaces all entries for these paths. A file that Git now tracks disappears from both sets.
 *
 * The two passes can see different states. Return null on a conflict or an error so the caller can retry
 * with one status command. A change after the first pass can still require a subsequent refresh.
 */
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
      val handler = createUntrackedCommand(repository, ignoredOnly)
      handler.addParameters(paths)
      if (ignoredOnly && shareTopLevelDirectory(paths)) handler.addParameters(ROOT_ANCHOR)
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
    logger<GitUntrackedFilesHolder>().debug("Retrying partial refresh with git status", e)
    return null
  }
  return GitUntrackedRefreshResult(untracked, ignored).takeIf { it.isConsistentWith(files, root.isCaseSensitive) }
}

// For build/deep/file, Git can report the ignored ancestor build/ above the common prefix build/deep/.
// Add a path outside that prefix or ls-files can fail with "directory entry not superset of prefix".
// Use .git/HEAD because Git 2.27 can also match .gitignore for .git.
private fun shareTopLevelDirectory(paths: List<String>): Boolean {
  val firstDirectory = paths.first().substringBefore('/') + "/"
  return paths.all { it.startsWith(firstDirectory) }
}

private fun createUntrackedCommand(repository: GitRepository, ignoredOnly: Boolean): GitLineHandler {
  val handler = GitLineHandler(repository.project, repository.root, GitCommand.LS_FILES)
  handler.setSilent(true)
  // A file named [ab] must not select the files a and b.
  handler.addCustomEnvironmentVariable("GIT_LITERAL_PATHSPECS", "1")
  handler.addParameters("--others", "--exclude-standard", "-z")
  if (ignoredOnly) handler.addParameters("--ignored", "--directory")
  handler.endOptions()
  return handler
}

private fun untrackedBatches(repository: GitRepository, files: List<FilePath>, withIgnored: Boolean): List<List<String>>? {
  val root = repository.root
  // Size the longer pass including its optional anchor. Unix argv uses NUL-terminated UTF-8 strings.
  val command = createUntrackedCommand(repository, ignoredOnly = withIgnored)
  if (withIgnored) command.addParameters(ROOT_ANCHOR)
  val budget = command.remainingCommandLineSpace()
  val relativeStart = root.path.length + if (root.path.endsWith('/')) 0 else 1
  val result = mutableListOf<List<String>>()
  var batch = mutableListOf<String>()
  var size = 0
  for (file in files) {
    if (file.isDirectory || !FileUtil.startsWith(file.path, root.path, root.isCaseSensitive, true)) return null
    val path = file.path.substring(relativeStart)
    // Decoding an invalid file name can replace bytes with this character.
    if (path.isEmpty() || REPLACEMENT_CHARACTER in path) return null
    val cost = commandArgumentSize(path)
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
