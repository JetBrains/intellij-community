// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.configurationStore

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.util.io.BufferExposingByteArrayOutputStream
import com.intellij.openapi.util.io.NioFiles
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

internal open class NioStorageFileWriter : StorageFileWriter() {
  override fun queueWrite(file: () -> Path, requestor: StorageManagerFileWriteRequestor, content: BufferExposingByteArrayOutputStream) {
    defer { writeNioFile(file(), requestor, content) }
  }

  override fun delete(file: () -> Path, requestor: StorageManagerFileWriteRequestor, recursive: Boolean) {
    defer { deleteNioFile(file(), requestor, recursive) }
  }

  protected open fun writeNioFile(path: Path, requestor: StorageManagerFileWriteRequestor, content: BufferExposingByteArrayOutputStream) {
    LOG.debug { "Save $path" }
    try {
      path.writeStorageFile(requestor) { content.writeTo(it) }
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      throw IOException("Cannot write $path", e)
    }
  }

  protected open fun deleteNioFile(path: Path, requestor: StorageManagerFileWriteRequestor, recursive: Boolean) {
    if (recursive) {
      NioFiles.deleteRecursively(path)
    }
    else {
      Files.deleteIfExists(path)
    }
  }
}
