// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.editorTabGrouping.impl

import com.intellij.injected.editor.VirtualFileWindow
import com.intellij.notebook.editor.BackedVirtualFile
import com.intellij.openapi.util.io.toNioPathOrNull
import com.intellij.openapi.vfs.JarFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.ArchiveFileSystem
import com.intellij.testFramework.LightVirtualFileBase
import java.nio.file.Path

private const val MAX_FILE_LINKS = 8

/** The paths of one tab at one moment, ready for a match outside the EDT. */
internal sealed interface TabSourcePaths {
  /** The paths of the files of the tab in the VFS form. An event on one of them or on a parent can change the owner. */
  val filePaths: Set<String>

  /** The source is still on its way, so the tab has no owner now. */
  data class Loading(override val filePaths: Set<String>) : TabSourcePaths

  /** The source is unknown or names no project. */
  data class Unowned(override val filePaths: Set<String>) : TabSourcePaths

  data class Ready(
    /** The path of the file of the tab itself. A scratch file here leaves the whole tab without an owner. */
    val ownPath: Path?,
    val paths: Set<Path>,
    val scope: Path?,
    override val filePaths: Set<String>,
  ) : TabSourcePaths
}

/** Reads only the names and the links of the files. */
internal fun TabFile.sourcePaths(): TabSourcePaths {
  val own = localFileOf(file)
  val known = source as? TabSource.Known
  val links = listOf(own) + known?.files.orEmpty().map(::localFileOf)
  val filePaths = links.mapNotNullTo(HashSet()) { (it as? FileLink.Local)?.vfsPath }
  if (links.any { it is FileLink.Broken }) return TabSourcePaths.Unowned(filePaths)
  return when (source) {
    TabSource.Unavailable -> TabSourcePaths.Unowned(filePaths)
    TabSource.Loading -> TabSourcePaths.Loading(filePaths)
    is TabSource.Known, null -> {
      val paths = links.mapNotNullTo(LinkedHashSet()) { (it as? FileLink.Local)?.path }
      known?.paths?.mapTo(paths) { it.normalize() }
      val scope = known?.scope?.normalize()
      if (paths.isEmpty() && scope == null) TabSourcePaths.Unowned(filePaths)
      else TabSourcePaths.Ready((own as? FileLink.Local)?.path, paths, scope, filePaths)
    }
  }
}

private sealed interface FileLink {
  class Local(val path: Path, val vfsPath: String) : FileLink

  /** A text with no file behind it. Its name and its path tell nothing. */
  data object NoFile : FileLink

  /** The file is gone, or its links do not end at a file. */
  data object Broken : FileLink
}

/** The local file that [file] shows, for example the notebook behind its text or the page behind its preview. */
private fun localFileOf(file: VirtualFile): FileLink {
  var current = file
  val visited = ArrayList<VirtualFile>(1)
  while (current.isValid) {
    val next = when (current) {
      is VirtualFileWindow -> current.delegate
      is BackedVirtualFile -> current.originFile
      is LightVirtualFileBase -> current.originalFile
      else -> null
    }
    if (next == null) return endOfLinks(current)
    visited.add(current)
    if (visited.size > MAX_FILE_LINKS || next in visited) return FileLink.Broken
    current = next
  }
  return FileLink.Broken
}

private fun endOfLinks(file: VirtualFile): FileLink {
  val vfsPath = when {
    file.isInLocalFileSystem -> file.path
    // The path of an entry holds the path of its archive, so this needs no lookup of the archive.
    file.fileSystem is ArchiveFileSystem -> file.path.substringBefore(JarFileSystem.JAR_SEPARATOR)
    else -> return FileLink.NoFile
  }
  val path = vfsPath.toNioPathOrNull() ?: return FileLink.Broken
  return FileLink.Local(path.normalize(), vfsPath)
}
