// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.configurationStore

import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.util.io.BufferExposingByteArrayOutputStream
import com.intellij.openapi.vfs.LargeFileWriteRequestor
import com.intellij.openapi.vfs.SafeWriteRequestor
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.isTooLarge
import com.intellij.openapi.vfs.newvfs.ManagingFS
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException
import java.nio.file.Path

internal class VfsStorageFileWriter : NioStorageFileWriter() {
  private val vfsOperations = ArrayList<VfsOperation>()
  internal val hasPendingWrites: Boolean get() = vfsOperations.isNotEmpty()

  override fun queueWrite(file: () -> Path, requestor: StorageManagerFileWriteRequestor, content: BufferExposingByteArrayOutputStream) {
    if (file().fileSystem == FileSystems.getDefault()) {
      vfsOperations.add(VfsOperation(file, requestor) { writeVfsFile(it, requestor, content) })
    }
    else {
      super.queueWrite(file, requestor, content)
    }
  }

  override fun delete(file: () -> Path, requestor: StorageManagerFileWriteRequestor, recursive: Boolean) {
    if (file().fileSystem == FileSystems.getDefault()) {
      vfsOperations.add(VfsOperation(file, requestor) { deleteVfsFile(it, requestor, recursive) })
    }
    else {
      super.delete(file, requestor, recursive)
    }
  }

  /** Refreshes cached entries that disappeared from disk and loads paths that appeared on disk. */
  internal fun refreshVfsEntries() {
    val fileManager = VirtualFileManager.getInstance()
    for (operation in vfsOperations) {
      var path = operation.localPath()
      var missingRoot: Path? = null
      while (path.parent != null && Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
        missingRoot = path
        path = path.parent
      }
      if (missingRoot != null) {
        fileManager.findFileByNioPath(missingRoot)?.let { VfsUtil.markDirtyAndRefresh(false, false, false, it) }
      }
      if (fileManager.findFileByNioPath(path) == null) {
        findFileByNioPathRefreshIfNeeded(path, operation.requestor)
      }
    }
  }

  /** Applies the pending VFS operations under the caller's write action. */
  internal fun applyVfsWrites() {
    for (operation in vfsOperations) {
      operation.apply(operation.localPath())
    }
  }

  private object LargeStorageWriteRequestor : StorageManagerFileWriteRequestor, SafeWriteRequestor, LargeFileWriteRequestor

  /** Creates the file if necessary. Writes through symlinks even when the target exceeds the VFS size limit. */
  private fun writeVfsFile(path: Path, requestor: StorageManagerFileWriteRequestor, content: BufferExposingByteArrayOutputStream) {
    LOG.debug { "Save $path" }
    val fileManager = VirtualFileManager.getInstance()
    val virtualFile = fileManager.findFileByNioPath(path) ?: run {
      val parent = getOrCreateVfsDirectory(path.parent, fileManager, requestor)
      parent.createChildData(requestor, path.fileName.toString())
    }
    if (!virtualFile.isWritable) {
      throw AccessDeniedException(path.toString())
    }

    virtualFile.bom = null
    val output = when {
      !virtualFile.isTooLarge() -> virtualFile.getOutputStream(requestor)
      Files.isSymbolicLink(path) -> ManagingFS.getInstance().getOutputStream(virtualFile, requestor, -1, -1)
      else -> virtualFile.getOutputStream(LargeStorageWriteRequestor)
    }
    output.use { content.writeTo(it) }
  }

  private fun deleteVfsFile(path: Path, requestor: StorageManagerFileWriteRequestor, recursive: Boolean) {
    val virtualFile = VirtualFileManager.getInstance().findFileByNioPath(path) ?: return
    if (!recursive && virtualFile.isDirectory) {
      throw IOException("Cannot delete a directory as a storage file: $path")
    }
    virtualFile.delete(requestor)
  }

  /** Creates any missing parent directories through the VFS with the storage [requestor]. */
  private fun getOrCreateVfsDirectory(path: Path, fileManager: VirtualFileManager, requestor: StorageManagerFileWriteRequestor): VirtualFile {
    val directory = fileManager.findFileByNioPath(path)
    if (directory != null) {
      if (!directory.isDirectory) {
        throw NotDirectoryException(path.toString())
      }
      return directory
    }

    val parentPath = path.parent ?: throw NoSuchFileException(path.toString())
    val parent = getOrCreateVfsDirectory(parentPath, fileManager, requestor)
    return parent.createChildDirectory(requestor, path.fileName.toString())
  }

  /** Holds a pending local operation and the requestor that tags its VFS events. */
  private class VfsOperation(val file: () -> Path, val requestor: StorageManagerFileWriteRequestor, val apply: (Path) -> Unit) {
    /** Resolves the current absolute path and checks that it still belongs to the default file system. */
    fun localPath(): Path {
      val path = file()
      if (path.fileSystem != FileSystems.getDefault()) {
        throw IOException("The storage file moved to a different file system: $path")
      }
      return path.toAbsolutePath()
    }
  }
}
