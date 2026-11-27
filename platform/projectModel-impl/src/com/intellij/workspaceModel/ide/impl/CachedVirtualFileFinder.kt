// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide.impl

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.VirtualFileWithId
import java.util.concurrent.atomic.AtomicReference

/**
 * Keeps the result of the last search for the file of one URL.
 *
 * A found file has the stamp [VirtualFileManager.getStructureModificationCount].
 * It stays in the cache until a file is created, deleted, moved or renamed. A write of a content or of an attribute does not drop it.
 *
 * An absent file has the stamp [VirtualFileManager.getModificationCount].
 * VFS can load a new file from the disk with no change of the structure counter, so that counter cannot prove that the file is still absent.
 */
internal class CachedVirtualFileFinder {
  private val cachedFile: AtomicReference<Pair<VirtualFile?, Long>> = AtomicReference(Pair(null, -1))

  fun cacheVirtualFile(file: VirtualFile) {
    cachedFile.set(Pair(file, VirtualFileManager.getInstance().structureModificationCount))
  }

  fun getCachedVirtualFile(): VirtualFile? {
    val (file, stamp) = cachedFile.get()
    return file?.takeIf { isCurrent(it, stamp, VirtualFileManager.getInstance()) }
  }

  fun findVirtualFile(url: String): VirtualFile? {
    val fileManager = VirtualFileManager.getInstance()
    val (cachedResult, stamp) = cachedFile.get()
    if (isCurrent(cachedResult, stamp, fileManager)) {
      return cachedResult
    }

    val structureCountBefore = fileManager.structureModificationCount
    val modCountBefore = fileManager.modificationCount
    val file = fileManager.findFileByUrl(url)
    // A counter can change during the search: the search creates a root or loads children, or the caller holds no read action
    // and a VFS event occurs. The result is then possibly out of date, so the cache does not keep it.
    if (file == null) {
      if (modCountBefore == fileManager.modificationCount) {
        cachedFile.set(Pair(null, modCountBefore))
      }
    }
    else if (file is VirtualFileWithId && structureCountBefore == fileManager.structureModificationCount) {
      cachedFile.set(Pair(file, structureCountBefore))
    }
    return file
  }

  private fun isCurrent(file: VirtualFile?, stamp: Long, fileManager: VirtualFileManager): Boolean {
    return if (file == null) stamp == fileManager.modificationCount else stamp == fileManager.structureModificationCount && file.isValid
  }
}
