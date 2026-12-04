// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework.junit5.fixture

import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.platform.eel.isWindows
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.util.io.delete
import com.intellij.util.system.WindowsFileLocks
import com.intellij.util.system.WindowsProcessInfo
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.io.IOException
import java.nio.file.FileSystemException
import java.nio.file.Path
import kotlin.io.path.Path

/** The number of times [deleteRecursivelyWithRetries] tries to delete before it gives up. */
private const val DELETE_ATTEMPTS = 10

/**
 * Deletes [path] with all its content, and tries again when the delete fails. If [path] does not exist, it does nothing.
 *
 * A delete can fail for a short time. A process can add a file to a directory after the delete of its content and before
 * the delete of the directory itself, for example Python that writes `__pycache__`, and the delete then throws
 * [java.nio.file.DirectoryNotEmptyException]. On Windows, a process that holds a file open blocks its delete.
 *
 * Each failed attempt is logged. When the last attempt but one fails on a local Windows path, the processes that hold
 * the path open are logged too. The last attempt throws its [IOException]. It blocks the thread, so call it on
 * [kotlinx.coroutines.Dispatchers.IO].
 */
@TestOnly
@ApiStatus.Internal
@Throws(IOException::class)
fun deleteRecursivelyWithRetries(path: Path) {
  val localWindows = path.getEelDescriptor().run { this is LocalEelDescriptor && osFamily.isWindows }
  repeat(DELETE_ATTEMPTS) { attempt ->
    try {
      path.delete(recursively = true)
      return
    }
    catch (e: IOException) {
      fileLogger.warn("Can't delete $path", e)
      // Only the last attempt reports the locks, because each report needs a kernel call per path.
      if (localWindows && e is FileSystemException && attempt == DELETE_ATTEMPTS - 1) {
        reportWindowsLocks(e.file?.let { file -> Path(file) } ?: path)
      }
      Thread.sleep(100)
    }
  }
  path.delete(recursively = true)
}

/**
 * Writes the processes that hold [path] open to the log. Windows only.
 *
 * Windows does not delete a file that a process holds open, so these processes are the reason the delete failed.
 */
private fun reportWindowsLocks(path: Path) {
  WindowsFileLocks.processesUsingPath(path).fold(
    onSuccess = { processes ->
      for (handle in processes) {
        // The kernel gives the command line only to a reader with enough rights, so fall back to the JVM view.
        val info = WindowsProcessInfo.get(handle.pid()).getOrElse { handle.info() }
        fileLogger.warn("Path $path is locked by $info")
      }
    },
    onFailure = { fileLogger.warn("Can't read the locks of $path", it) },
  )
}

private val fileLogger = fileLogger()
