package com.intellij.python.junit5Tests.framework.winLockedFile

import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.SystemInfoRt
import com.intellij.platform.eel.isWindows
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.python.junit5Tests.framework.winLockedFile.impl.deleteCheckLockingImpl
import com.intellij.testFramework.junit5.fixture.deleteRecursivelyWithRetries
import com.intellij.util.system.WindowsFileLocks
import com.jetbrains.python.Result
import com.jetbrains.python.venvReader.Directory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.Path

/**
 * Returns list of processes that locked [path] on Windows, much like Linux `lsof(8)` and BSD `fstat(1)`.
 * [path] must be a file or a directory accessible by user.
 * Only works on Windows, so check [SystemInfoRt.isWindows] before calling
 */
fun getProcessLockedPath(path: Path): Result<List<ProcessHandle>, @NlsSafe String> = WindowsFileLocks.processesUsingPath(path).fold(
  onSuccess = { Result.success(it) },
  onFailure = { Result.failure(it.message ?: it.toString()) }
)

/**
 * Deletes [dir] with all its content. If [dir] does not exist, it does nothing.
 *
 * On Windows, a process that runs a file blocks the delete of that file. So when [dir] is on a Windows machine, this
 * function stops each process that blocks a file in [dir] and whose executable name matches [processesToKillIfLocked],
 * and then tries again. By default, these are Python, pip and conda. If a process continues to block a file, it throws
 * [FileLockedException]. On other machines, such as WSL or Docker, a file is never blocked, so a plain delete is
 * sufficient.
 *
 * A process can still add a file while the directory is deleted, for example Python that writes `__pycache__`, so each
 * delete tries again, see [deleteRecursivelyWithRetries].
 *
 * The machine is the Eel machine of [dir], not the machine of the IDE. So a test can call this function for any
 * directory, and it does not need an OS check of its own.
 */
@Throws(IOException::class, FileLockedException::class)
suspend fun deleteCheckLocking(dir: Directory, vararg processesToKillIfLocked: Regex = arrayOf(PYTHON)) {
  val eelDescriptor = dir.getEelDescriptor()
  withContext(Dispatchers.IO) {
    if (eelDescriptor.osFamily.isWindows) {
      deleteCheckLockingImpl(dir, *processesToKillIfLocked)
    }
    else {
      deleteRecursivelyWithRetries(dir)
    }
  }
}


private val PYTHON = Regex("^(python|pip|conda)[0-9.]*\\.exe$")

