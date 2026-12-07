// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.configurationStore

import com.intellij.openapi.util.io.BufferExposingByteArrayOutputStream
import com.intellij.openapi.util.io.NioFiles
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import java.nio.file.FileSystems
import java.nio.file.Path

/**
 * Collects VFS events for NIO changes when `ide.configuration.store.use.legacy.nio.write` is true.
 * The caller submits the events to the refresh queue after the save.
 */
internal class RefreshingNioStorageFileWriter(private val events: MutableList<VFileEvent>) : NioStorageFileWriter() {
  override fun writeNioFile(path: Path, requestor: StorageManagerFileWriteRequestor, content: BufferExposingByteArrayOutputStream) {
    val parentPath = if (path.fileSystem == FileSystems.getDefault()) path.toAbsolutePath().parent else null
    val virtualFile = parentPath?.let {
      NioFiles.createDirectories(it)
      findFileByNioPathRefreshIfNeeded(path, requestor = RELOADING_STORAGE_WRITE_REQUESTOR)
    }
    val parent = if (virtualFile == null && parentPath != null) VirtualFileManager.getInstance().findFileByNioPath(parentPath) else null

    super.writeNioFile(path, requestor, content)
    when {
      virtualFile != null -> events.add(updatingEvent(path, virtualFile))
      parent != null -> events.add(creationEvent(path, parent))
    }
  }

  override fun deleteNioFile(path: Path, requestor: StorageManagerFileWriteRequestor, recursive: Boolean) {
    val virtualFile = findFileByNioPathRefreshIfNeeded(path, requestor = RELOADING_STORAGE_WRITE_REQUESTOR)
    super.deleteNioFile(path, requestor, recursive)
    if (virtualFile != null && virtualFile.isValid) {
      events.add(VFileDeleteEvent(requestor, virtualFile))
    }
  }
}
