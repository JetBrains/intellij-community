// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.find.impl

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.find.DirectorySearchEngine
import com.intellij.find.DirectorySearchEngine.FileSearchCandidate
import com.intellij.openapi.application.readAction
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.util.indexing.DumbModeAccessType
import com.intellij.util.indexing.FileBasedIndex
import com.intellij.util.indexing.IdFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import java.nio.file.Path

private val LOG = logger<FilesByNameSearch>()

/**
 * Finds the files of one name below folders. A name search engine ([DirectorySearchEngine]) answers when it serves each
 * folder. [FilenameIndex] answers in the other cases, when the process has a [FileBasedIndex]. So a caller does not know
 * which one answers.
 *
 * An engine of a positive weight serves a folder, such as the engine of minima in JetBrains Focus. The default engine
 * has the weight `0`, and it walks the disk, so it does not count. An engine needs no VFS load of the folders below a
 * root, and it can hold fewer files than the disk. For example, minima skips the files that Git ignores.
 */
@ApiStatus.Internal
object FilesByNameSearch {
  /**
   * The files named [name] below [roots] that [scope] holds, the file directly in a root included.
   * A directory of that name counts too, as in [FilenameIndex].
   * Null when no engine answers for each root and the process has no [FileBasedIndex].
   * JetBrains Focus has no [FileBasedIndex] before the move to the smart mode. The caller then walks the folders itself.
   *
   * When an engine answers for each root, the result comes from the engines. In the other cases, [FilenameIndex] answers
   * with [scope] and [idFilter]. That query ignores the dumb mode with [DumbModeAccessType.RELIABLE_DATA_ONLY], because
   * the VFS serves the filename index by default. It then finds only a file that the VFS holds, and it does not filter
   * by [roots].
   */
  suspend fun findFiles(name: String, roots: Collection<Path>, scope: GlobalSearchScope, idFilter: IdFilter?): List<VirtualFile>? =
    findFiles(name, roots, scope, idFilter, hasFileBasedIndex = FileBasedIndex.getInstanceIfDefined() != null)

  /** [findFiles] with the presence of a [FileBasedIndex] given. A test application always has the index. */
  @VisibleForTesting
  internal suspend fun findFiles(
    name: String,
    roots: Collection<Path>,
    scope: GlobalSearchScope,
    idFilter: IdFilter?,
    hasFileBasedIndex: Boolean,
  ): List<VirtualFile>? {
    val files = filesFromEngines(name, roots)
    if (files == null) {
      // Without a FileBasedIndex, FilenameIndex reports no file and no error.
      if (!hasFileBasedIndex) return null
      return filesFromFilenameIndex(name, scope, idFilter)
    }
    return readAction { files.filter { it.isValid && scope.contains(it) } }
  }
}

/** The files named [name] below each of [roots], or null when no engine answers for one of them. */
private suspend fun filesFromEngines(name: String, roots: Collection<Path>): List<VirtualFile>? = withContext(Dispatchers.IO) {
  // An engine can wait for a process, so it runs off the EDT and outside a read action, as its contract asks.
  val engines = DirectorySearchEngine.EP_NAME.extensionList.filter { it.canSearchNames() }
  if (engines.isEmpty()) return@withContext null
  val result = ArrayList<VirtualFile>()
  for (root in roots) {
    val directory = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root)?.takeIf { it.isDirectory } ?: return@withContext null
    val engine = engines
      .map { it to it.getWeight(directory) }
      .filter { (_, weight) -> weight > 0 }
      .maxByOrNull { (_, weight) -> weight }
      ?.first ?: return@withContext null
    // A candidate resolves outside a read action, as its contract asks.
    val files = exactNameCandidates(engine, directory, name)?.mapNotNull { it.resolveVirtualFile() } ?: return@withContext null
    result += readAction { files.filter { it.isValid && VfsUtilCore.isAncestor(directory, it, false) } }
  }
  result
}

/** The candidates of [engine] named exactly [name], or null when the engine fails or steps aside. */
private fun exactNameCandidates(engine: DirectorySearchEngine, directory: VirtualFile, name: String): List<FileSearchCandidate>? {
  val candidates = ArrayList<FileSearchCandidate>()
  try {
    // An engine can still send another name, so the name check stays.
    engine.searchExactName(directory, name) { candidate -> if (candidate.name == name) synchronized(candidates) { candidates.add(candidate) } }
  }
  catch (e: Throwable) {
    rethrowControlFlowException(e)
    LOG.info("The name search engine $engine gave no files named $name below ${directory.path}: $e")
    return null
  }
  return synchronized(candidates) { candidates.toList() }
}

private suspend fun filesFromFilenameIndex(name: String, scope: GlobalSearchScope, idFilter: IdFilter?): List<VirtualFile> =
  readAction {
    // The list must be built inside the read action. A suspending `readAction` is cancelled and retried when a
    // write action starts, and a list outside the block would then hold every hit twice.
    val hits = ArrayList<VirtualFile>()
    DumbModeAccessType.RELIABLE_DATA_ONLY.ignoreDumbMode(Runnable {
      FilenameIndex.processFilesByNames(setOf(name), true, scope, idFilter) { file ->
        // `FileBasedIndexScanUtil` reports whatever `findFileById` returns, and it checks no validity.
        if (file.isValid) {
          hits.add(file)
        }
        true
      }
    })
    hits
  }
