// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.navigation

import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.vcs.patch.lang.psi.PatchPathLine
import com.intellij.platform.vcs.patch.lang.psi.PatchPathLine.PatchPath
import com.intellij.platform.vcs.patch.lang.psi.util.PatchStructure
import com.intellij.platform.vcs.patch.lang.psi.util.unescapeOrNull
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiManager
import com.intellij.psi.impl.source.resolve.reference.impl.providers.FileReference
import com.intellij.psi.impl.source.resolve.reference.impl.providers.FileReferenceSet
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.CachedValue
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiModificationTracker
import org.jetbrains.annotations.ApiStatus

/**
 * The [PatchPathReference] of each segment of a path of a [PatchPathLine]. A `/` and a `\` separate the segments.
 * The references cover the path without the quotes and without the `a/` or `b/` prefix.
 * In a path with escapes, see [PatchPath.writtenPath], a `\` starts an escape, so only a `/` separates the segments.
 * The reference of a segment covers the segment as written, and its text is the decoded segment.
 *
 * The base directories are the project directory, then the VCS roots, then the content roots, each directory once.
 * A [PatchPath.shortened] path is the end of a longer path. It resolves in the prefix directories instead: for each
 * path of [PatchStructure.sectionPathsOf] that ends with `/` and the shortened path, the directory at the rest of the
 * section path in each base directory. When no prefix directory exists, the shortened path resolves in the base
 * directories. The prefix directories need no index, so a shortened path also resolves in dumb mode.
 * A reference lists its candidates in this order, each candidate once:
 * 1. The chain candidates. Segment 0 resolves in each context directory, and each later segment in the candidates of the
 *    segment before it. This is the resolve of [FileReference], and it reads only the VFS.
 * 2. The suffix candidates: [suffixFiles], or the parent of a suffix file that has the segment as its name.
 *
 * [suffixFiles] are more files with the name of the last segment. The file with more trailing segments equal to the
 * path comes first, then the file with the smaller [VirtualFile.getPath]. Apply Patch finds a base by the same suffix
 * rule. In smart mode, the files come from [FilenameIndex] in the project scope.
 * In dumb mode, the files are at a trailing part of the path relative to each base directory.
 *
 * `MatchPatchPaths` itself is not reused: it works on `FilePatch` objects and chooses one base per patch, but the
 * reference lists every candidate.
 *
 * The suffix lookup needs no index in dumb mode, so the reference works in JetBrains Light, which stays in dumb mode
 * until the upgrade. [FileReference] keeps the chain candidates in `ResolveCache`, which keeps an entry after the end
 * of dumb mode. So the suffix candidates stay out of it: their cache depends on [PsiModificationTracker.MODIFICATION_COUNT],
 * which changes when dumb mode starts and ends.
 */
@ApiStatus.Internal
class PatchPathReferenceSet(element: PatchPathLine, patchPath: PatchPath)
  : FileReferenceSet(patchPath.path, element, patchPath.pathRange(element.text).startOffset, null,
                     SystemInfo.isFileSystemCaseSensitive, true) {

  private val shortened = patchPath.shortened

  private val suffixFilesCache: CachedValue<List<VirtualFile>> by lazy {
    val project = element.project
    CachedValuesManager.getManager(project).createCachedValue {
      CachedValueProvider.Result.create(computeSuffixFiles(), PsiModificationTracker.MODIFICATION_COUNT,
                                        VirtualFileManager.VFS_STRUCTURE_MODIFICATIONS, ProjectRootManager.getInstance(project))
    }
  }

  override fun createFileReference(range: TextRange, index: Int, text: String): FileReference =
    PatchPathReference(this, range, index, text)

  /**
   * Splits a path with escapes at its written `/` characters. The constructor of [FileReferenceSet] calls this function,
   * so it reads the written path from the element and not from a field.
   */
  override fun reparse(str: String, startInElement: Int): List<FileReference> {
    val lineText = element.text
    val writtenPath = PatchPathLine.pathsOf(lineText).firstOrNull { it.pathRange(lineText).startOffset == startInElement && it.path == str }
                        ?.writtenPath
    if (writtenPath == null || writtenPath == str) return super.reparse(str, startInElement)
    val result = ArrayList<FileReference>()
    var start = 0
    while (true) {
      val end = writtenPath.indexOf('/', start).let { if (it < 0) writtenPath.length else it }
      val segment = writtenPath.substring(start, end)
      val decoded = unescapeOrNull(segment) ?: segment
      result += createFileReference(TextRange(startInElement + start, startInElement + end), result.size, decoded)
      if (end == writtenPath.length) return result
      start = end + 1
    }
  }

  override fun isSoft(): Boolean = true

  override fun findSeparatorOffset(sequence: CharSequence, startingFrom: Int): Int {
    for (index in startingFrom until sequence.length) {
      if (sequence[index] == '/' || sequence[index] == '\\') return index
    }
    return -1
  }

  override fun findSeparatorLength(sequence: CharSequence, atOffset: Int): Int {
    val char = sequence.getOrNull(atOffset)
    return if (char == '/' || char == '\\') 1 else 0
  }

  override fun computeDefaultContexts(): Collection<PsiFileSystemItem> {
    val psiManager = PsiManager.getInstance(element.project)
    val baseDirectories = baseDirectories()
    val directories = if (shortened) prefixDirectories(baseDirectories).ifEmpty { baseDirectories } else baseDirectories
    return directories.mapNotNull { psiManager.findDirectory(it) }
  }

  /** Returns the prefix directories of a shortened path: see the class KDoc. */
  private fun prefixDirectories(baseDirectories: Collection<VirtualFile>): Collection<VirtualFile> {
    val suffix = "/" + pathString.replace('\\', '/')
    val result = LinkedHashSet<VirtualFile>()
    for (sectionPath in PatchStructure.sectionPathsOf(element.containingFile)) {
      val path = sectionPath.replace('\\', '/')
      if (!path.endsWith(suffix)) continue
      val prefix = path.removeSuffix(suffix)
      baseDirectories.mapNotNullTo(result) { base -> base.findFileByRelativePath(prefix)?.takeIf { it.isDirectory } }
    }
    return result
  }

  /** Returns the suffix candidates of the reference at [index]: the suffix file, or its parent at the depth of [index]. */
  fun suffixCandidates(index: Int): List<VirtualFile> {
    val depth = allReferences.lastIndex - index
    return suffixFilesCache.value.mapNotNull { file ->
      if (matchingSegments(file) <= depth) return@mapNotNull null
      var current: VirtualFile? = file
      repeat(depth) { current = current?.parent }
      current
    }
  }

  private fun computeSuffixFiles(): List<VirtualFile> {
    val segments = allReferences.map { it.text }
    val name = segments.lastOrNull()
    if (name.isNullOrEmpty()) return emptyList()
    val files = if (DumbService.isDumb(element.project)) {
      trailingPathFiles(segments)
    }
    else {
      FilenameIndex.getVirtualFilesByName(name, GlobalSearchScope.projectScope(element.project))
    }
    return files.distinct().sortedWith(compareByDescending<VirtualFile> { matchingSegments(it) }.thenBy { it.path })
  }

  private fun baseDirectories(): Collection<VirtualFile> {
    val project = element.project
    val result = LinkedHashSet<VirtualFile>()
    project.guessProjectDir()?.let { result += it }
    ProjectLevelVcsManager.getInstance(project).allVcsRoots.mapTo(result) { it.path }
    result += ProjectRootManager.getInstance(project).contentRoots
    return result
  }

  /** Returns the files at each trailing part of [segments] without the first segment, relative to the base directories. */
  private fun trailingPathFiles(segments: List<String>): List<VirtualFile> {
    val baseDirectories = baseDirectories()
    return (1 until segments.size).flatMap { start ->
      val path = segments.subList(start, segments.size).joinToString("/")
      baseDirectories.mapNotNull { it.findFileByRelativePath(path) }
    }
  }

  /**
   * Returns the number of trailing segments equal to the name of [file] and the names of its parents, like
   * `MatchPatchPaths.compareNamesImpl`.
   */
  private fun matchingSegments(file: VirtualFile): Int {
    val references = allReferences
    var current: VirtualFile? = file
    var index = references.lastIndex
    while (current != null && index >= 0 && current.name == references[index].text) {
      current = current.parent
      index--
    }
    return references.lastIndex - index
  }
}

