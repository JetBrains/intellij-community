package com.intellij.ide.starter.utils

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.ide.starter.path.GlobalPaths
import com.intellij.platform.eel.path.EelPath
import com.intellij.tools.ide.util.common.logError
import com.intellij.tools.ide.util.common.logOutput
import com.intellij.util.ThreeState
import com.intellij.util.io.Compressor
import com.intellij.util.io.createDirectories
import com.intellij.util.io.zip.JBZipFile
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.FileStore
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.extension
import kotlin.io.path.fileSize
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readAttributes
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

object FileSystem {

  /** Timeout for one extraction. */
  private val DEFAULT_UNPACK_TIMEOUT = 30.minutes

  fun String.cleanPathFromSlashes(replaceWith: String = ""): String = this
    .replace("\"", replaceWith)
    .replace("/", replaceWith)

  /** Compresses [sourceToCompress] into [outputArchive], both on the host machine. */
  fun compressToZip(sourceToCompress: Path, outputArchive: Path) {
    if (sourceToCompress.extension == "zip") {
      logOutput("Looks like $sourceToCompress is already a zip file")
      return
    }

    outputArchive.deleteRecursivelyQuietly()
    outputArchive.parent.createDirectories()

    Compressor.Zip(outputArchive).use { it.addDirectory(sourceToCompress) }
  }

  /**
   * Extracts [archive] into [targetDir] if [targetDir] has no content.
   * A work directory that an earlier extraction left behind does not count as content.
   */
  fun unpackIfMissing(archive: Path, targetDir: Path) {
    val hasContent = Files.isDirectory(targetDir) && Files.newDirectoryStream(targetDir).use { entries ->
      entries.any { !it.name.startsWith(UNPACK_WORK_DIR_PREFIX) }
    }
    if (hasContent) {
      return
    }

    unpack(archive, targetDir)
  }

  /** Extracts [archive] into [targetDir] with the default timeout of 30 minutes. See the overload with a timeout. */
  fun unpack(archive: Path, targetDir: Path) {
    unpack(archive, targetDir, DEFAULT_UNPACK_TIMEOUT)
  }

  /**
   * Extracts [archive] into [targetDir] on the Eel of [targetDir], for example on the host machine, in WSL, or in a Docker container.
   * The method extracts [archive] into a work directory and then moves the entries into [targetDir].
   *
   * @param timeout limits the transfer, the extraction, the permission change and the move.
   * @throws IOException if the extraction fails. If the disk is full, the failure has a disk usage report as suppressed.
   * @throws IllegalStateException if [targetDir] is not on the host machine and the JVM does not use `MultiRoutingFileSystemProvider`.
   */
  fun unpack(archive: Path, targetDir: Path, timeout: Duration) {
    FileSystemEel.unpackOnEel(archive, targetDir, timeout)
  }

  /**
   * Adds a disk usage report to [failure] as suppressed if [failure] or one of its causes reports a full disk.
   */
  internal fun addNoSpaceDiagnostics(failure: Throwable, archive: Path, targetDir: Path) {
    if (!failure.isNoSpaceLeft()) return
    try {
      failure.addSuppressed(IOException(buildString {
        appendLine("No space left while extracting $archive to $targetDir")
        appendLine(getDiskUsageDiagnostics())
      }))
    }
    catch (diagnosticError: Exception) {
      rethrowControlFlowException(diagnosticError)
      failure.addSuppressed(diagnosticError)
    }
  }

  /**
   * Extracts [archive] into [targetDir] on the Eel of [targetDir].
   *
   * @throws IOException if the extraction fails or exceeds [timeout]. A timeout is not a cancellation,
   * so a timeout in a child coroutine also fails its parent.
   * @throws IllegalStateException if [targetDir] is not on the host machine and the JVM does not use `MultiRoutingFileSystemProvider`.
   */
  suspend fun unpackReplacingRoot(archive: Path, targetDir: EelPath, timeout: Duration = DEFAULT_UNPACK_TIMEOUT): EelPath =
    FileSystemEel.extractReplacingRoot(archive, targetDir, timeout)

  /**
   * Delete [Path] recursively quietly, suppressing any exceptions that occur while attempting to read, open, or delete any entries under
   * the given file tree.
   */
  @OptIn(ExperimentalPathApi::class)
  fun Path.deleteRecursivelyQuietly(): Boolean {
    val attempts = 10
    repeat(attempts) { attempt ->
      runCatching { deleteRecursively() }
        .onSuccess { return true }
        .onFailure { error ->
          if (attempt == attempts - 1) logError("Failed to delete $this after $attempts attempts", error)
        }
    }
    return false
  }

  fun Path.listDirectoryEntriesQuietly(): List<Path>? = runCatching { listDirectoryEntries() }.getOrNull()

  /**
   * Returns the name of the single top-level directory in [zipFile]. The function ignores [IGNORED_ROOT_ENTRIES].
   * The function reads `\` as a separator and ignores the empty and the `.` segments of an entry name, for example in `project/./`.
   * The function opens [zipFile] only for reading, so [zipFile] can be on a read-only file system.
   * @throws IllegalStateException if [zipFile] has more than one root, or if its only root is a file.
   */
  fun singleTopLevelDirectoryName(zipFile: Path): String {
    val roots = LinkedHashMap<String, Boolean>()
    JBZipFile(zipFile, StandardCharsets.UTF_8, true, ThreeState.UNSURE).use { zip ->
      for (entry in zip.entries) {
        val name = entry.name.replace('\\', '/')
        val segments = name.split('/').filter { it.isNotEmpty() && it != "." }
        val root = segments.firstOrNull()?.takeIf { it !in IGNORED_ROOT_ENTRIES } ?: continue
        roots[root] = roots[root] == true || segments.size > 1 || name.endsWith('/')
      }
    }
    check(roots.size == 1) { "Expected exactly one top-level entry in $zipFile to strip, got: ${roots.keys.sorted().joinToString()}" }
    val (name, isDirectory) = roots.entries.single()
    check(isDirectory) { "Expected a directory as the top-level entry in $zipFile, got the file: $name" }
    return name
  }

  fun Path.getFileOrDirectoryPresentableSize(): String {
    // explicitly call readAttributes() to reduce the number of system calls
    val attributes = try {
      readAttributes<BasicFileAttributes>()
    }
    catch (_: Exception) {
      return "N/A"
    }
    val size: Long = if (attributes.isRegularFile) {
      attributes.size()
    }
    else {
      try {
        Files.walk(this).use { pathStream ->
          pathStream.mapToLong { p: Path ->
            val attributes = p.readAttributes<BasicFileAttributes>()
            if (attributes.isRegularFile) {
              attributes.size()
            }
            else 0
          }.sum()
        }
      }
      catch (_: Exception) {
        // Files may be deleted by concurrent processes (e.g., IDE indexer) during the walk
        return "N/A"
      }
    }
    return size.formatSize()
  }

  fun Path.getDirectoryTreePresentableSizes(depth: Int = 1): String {
    val thisPath = this
    return buildString {
      try {
        Files.walk(thisPath, depth).use { dirStream ->
          dirStream.forEach { child ->
            if (child == thisPath) {
              appendLine("Total size: ${thisPath.getFileOrDirectoryPresentableSize()}")
            }
            else {
              val indent = "  ".repeat(thisPath.relativize(child).nameCount)
              appendLine("$indent${thisPath.relativize(child)}: " + child.getFileOrDirectoryPresentableSize())
            }
          }
        }
      }
      catch (_: Exception) {
        // Files may be deleted by concurrent processes (e.g., IDE indexer) during the walk
        appendLine("(some entries skipped due to concurrent file changes)")
      }
    }
  }

  fun getDiskUsageDiagnostics(): String {
    val paths = GlobalPaths.instance

    return buildString {
      appendLine("Disk usage by integration tests (home ${paths.testHomePath})")
      appendLine(Files.getFileStore(paths.testHomePath).getDiskInfo())
    }
  }

  fun Path.isFileUpToDate(): Boolean {
    if (!this.isRegularFile()) {
      logOutput("File $this does not exist")
      return false
    }
    return if (this.fileSize() <= 0) {
      logOutput("File $this is empty")
      false
    }
    else {
      this.isUpToDate()
    }
  }

  fun Path.isDirUpToDate(): Boolean {
    if (!this.isDirectory()) {
      logOutput("Path $this does not exist")
      return false
    }
    return if (this.fileSize() <= 0) {
      logOutput("Project dir $this is empty")
      false
    }
    else {
      this.isUpToDate()
    }
  }

  /**
   * A directory is considered up to date if it was modified within the last day.
   */
  private fun Path.isUpToDate(): Boolean {
    val timeSinceLastModified = (System.currentTimeMillis() - Files.getLastModifiedTime(this).toMillis()).milliseconds

    // less then a day ago
    val upToDate = timeSinceLastModified < 1.days
    if (upToDate) {
      logOutput("$this is up to date")
    }
    else {
      logOutput("$this is not up to date")
    }
    return upToDate
  }
}

/** Returns `true` if this failure or one of its causes reports a full disk. */
internal fun Throwable.isNoSpaceLeft(): Boolean =
  generateSequence(this) { failure -> failure.cause?.takeIf { it !== failure } }
    .take(MAX_CAUSE_DEPTH)
    .any { it.message?.contains("No space left on device") == true }

private const val MAX_CAUSE_DEPTH = 32

fun FileStore.getDiskInfo(): String = buildString {
  appendLine("Disk info of ${name()}")
  appendLine("  Total space: " + totalSpace.formatSize())
  appendLine("  Unallocated space: " + unallocatedSpace.formatSize())
  appendLine("  Usable space: " + usableSpace.formatSize())
}
