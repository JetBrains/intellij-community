package com.intellij.ide.starter.utils

import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.fs.EelFileInfo
import com.intellij.platform.eel.fs.EelFileSystemApi
import com.intellij.platform.eel.fs.EelFileUtils
import com.intellij.platform.eel.fs.EelPosixFileInfo
import com.intellij.platform.eel.fs.EelPosixFileInfoImpl
import com.intellij.platform.eel.fs.EelWindowsFileInfo
import com.intellij.platform.eel.fs.WalkDirectoryEntry
import com.intellij.platform.eel.fs.WalkDirectoryEntryPosix
import com.intellij.platform.eel.fs.WalkDirectoryEntryResult
import com.intellij.platform.eel.fs.WalkDirectoryEntryWindows
import com.intellij.platform.eel.fs.listDirectoryWithAttrs
import com.intellij.platform.eel.fs.stat
import com.intellij.platform.eel.fs.walkDirectory
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.platform.eel.provider.equalsMayBeUsingMachine
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.eel.provider.toEelApi
import com.intellij.platform.eel.provider.utils.EelFileTransferAttributesStrategy
import com.intellij.platform.eel.provider.utils.EelPathTransfer
import com.intellij.platform.eel.provider.utils.getOrThrowFileSystemException
import com.intellij.platform.eel.provider.utils.throwFileSystemException
import com.intellij.tools.ide.util.common.logError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.util.EnumSet
import kotlin.io.path.extension
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.time.Duration

/** The name prefix of a work directory that an extraction creates in its target directory. */
internal const val UNPACK_WORK_DIR_PREFIX: String = ".starter-unpack-"

/** Top-level archive entries that the single root check ignores. */
internal val IGNORED_ROOT_ENTRIES: Set<String> = setOf("__MACOSX", "README.md")

internal object FileSystemEel {
  /** The name of the directory in the work directory that holds the previous root after the first rename of [extractReplacingRoot]. */
  private const val BACKUP_NAME = "backup"

  private const val POSIX_OWNER_RW_MASK = 0b110_000_000
  private const val POSIX_OWNER_RX_MASK = 0b101_000_000
  private const val POSIX_OWNER_RWX_MASK = 0b111_000_000
  private const val POSIX_ANY_EXECUTE_MASK = 0b001_001_001

  private val ZIP_ALIAS_EXTENSIONS = setOf("ijx", "jar")

  /**
   * Extracts [archive] into [targetDir] on the Eel of [targetDir] and blocks the thread until the extraction ends.
   * The extraction stops after [timeout]. Then the function throws an [IOException].
   */
  @Suppress("RAW_RUN_BLOCKING")
  fun unpackOnEel(archive: Path, targetDir: Path, timeout: Duration) {
    runBlocking { extract(archive, targetDir, timeout) }
  }

  /**
   * Extracts [archive] and moves the entries into [targetDir].
   * A directory merges with the directory of the same name. Another entry replaces the entry of the same name.
   */
  suspend fun extract(archive: Path, targetDir: Path, timeout: Duration) {
    val target = targetDir.toAbsolutePath().normalize()
    extractStaged(archive, target, timeout) { eel, staged, _ -> merge(eel, staged, target) }
  }

  /**
   * Extracts [archive] and replaces the directory in [targetDir] that has the name of the archive root. Returns the new root.
   * The function replaces the root with two renames. If the second rename fails, the cleanup deletes the previous root.
   */
  suspend fun extractReplacingRoot(archive: Path, targetDir: EelPath, timeout: Duration): EelPath {
    val target = targetDir.asNioPath()
    val rootName = extractStaged(archive, target, timeout) { _, staged, work ->
      runInterruptible(Dispatchers.IO) {
        val stagedRoot = singleRoot(archive, staged)
        val root = target.resolve(stagedRoot.name)
        if (Files.exists(root, LinkOption.NOFOLLOW_LINKS)) Files.move(root, work.resolve(BACKUP_NAME))
        Files.move(stagedRoot, root)
        root.name
      }
    }
    return targetDir.resolve(rootName)
  }

  /**
   * Extracts [archive] into a new work directory in [target] and runs [action] on the result.
   * Before [action], the function gives the owner read and write access to the result.
   * Before the function deletes the work directory, it gives the owner the same access to the backup of [extractReplacingRoot].
   * On POSIX, a non-root user cannot delete the children of a read-only directory.
   */
  private suspend fun <T : Any> extractStaged(
    archive: Path,
    target: Path,
    timeout: Duration,
    action: suspend (eel: EelApi, staged: Path, work: Path) -> T,
  ): T {
    var createdTarget = false
    var workDir: Path? = null
    var eel: EelApi? = null
    val result = runCatching {
      withTimeoutOrNull(timeout) {
        val resolvedEel = target.getEelDescriptor().toEelApi().also { eel = it }
        val work = withContext(Dispatchers.IO) {
          createdTarget = createDirectoryIfMissing(target)
          Files.createTempDirectory(target, UNPACK_WORK_DIR_PREFIX).also { workDir = it }
        }
        val staged = work.resolve("staged")
        resolvedEel.archive.extract(archiveOnEel(archive, work), staged.asEelPath())
        grantOwnerAccess(resolvedEel, staged.asEelPath())
        action(resolvedEel, staged, work)
      } ?: throw IOException("Unpacking $archive exceeded the timeout of $timeout")
    }
    val leftover = if (createdTarget && result.isFailure) target else workDir
    withContext(NonCancellable + Dispatchers.IO) {
      runCatching {
        val backup = workDir?.resolve(BACKUP_NAME)
        if (backup != null && Files.exists(backup, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(backup)) {
          grantOwnerAccess(eel ?: target.getEelDescriptor().toEelApi(), backup.asEelPath())
        }
        leftover?.let(EelFileUtils::deleteRecursively)
      }
    }.onFailure { logError("Failed to delete $leftover after the extraction of $archive", it) }
    return result.getOrThrow()
  }

  /** Creates [directory] and its missing parents. Returns `true` if the function created [directory] itself. */
  private fun createDirectoryIfMissing(directory: Path): Boolean {
    directory.parent?.let { Files.createDirectories(it) }
    return try {
      Files.createDirectory(directory)
      true
    }
    catch (e: FileAlreadyExistsException) {
      if (!Files.isDirectory(directory)) throw IOException("The extraction target must be a directory: $directory", e)
      false
    }
  }

  /**
   * Returns the path of [archive] on the Eel of [work].
   * If [archive] is on another machine or has a ZIP alias extension, the function copies it into [work].
   */
  private suspend fun archiveOnEel(archive: Path, work: Path): EelPath {
    val name = if (archive.extension in ZIP_ALIAS_EXTENSIONS) "${archive.name}.zip" else archive.name
    if (name == archive.name && archive.getEelDescriptor().equalsMayBeUsingMachine(work.getEelDescriptor())) {
      return archive.toAbsolutePath().asEelPath()
    }
    val source = withContext(Dispatchers.IO) { archive.toRealPath() }
    val copy = work.resolve(name)
    EelPathTransfer.incrementalWalkingTransfer(source, copy, EelFileTransferAttributesStrategy.Skip, null, null)
    return copy.asEelPath()
  }

  /**
   * Gives the owner read and write access in the tree at [root] and skips symbolic links.
   * [EelFileSystemApi.walkDirectory] streams the metadata of the whole tree in one call.
   * If a directory lacks read or search access, [grantOwnerAccessTopDown] opens each directory before it lists the children.
   */
  private suspend fun grantOwnerAccess(eel: EelApi, root: EelPath) {
    var needsTopDown = false
    try {
      eel.fs.walkDirectory(root)
        .readMetadata(true)
        .yieldSymlinks(false)
        .eelIt()
        .collect { item ->
          when (item) {
            is WalkDirectoryEntryResult.Ok -> {
              if (!grantEntryAccess(item.value)) needsTopDown = true
            }
            is WalkDirectoryEntryResult.Error -> {
              if (item.error is EelFileSystemApi.WalkDirectoryError.PermissionDenied) {
                needsTopDown = true
              }
              else {
                item.error.throwFileSystemException()
              }
            }
          }
        }
    }
    catch (_: AccessDeniedException) {
      needsTopDown = true
    }
    catch (e: UncheckedIOException) {
      if (e.cause is AccessDeniedException) needsTopDown = true else throw e.cause ?: e
    }
    if (needsTopDown) grantOwnerAccessTopDown(eel, root)
  }

  /**
   * Gives the owner read and write access to [entry].
   * Returns `false` if [entry] was a POSIX directory without read or search access for the owner.
   */
  private suspend fun grantEntryAccess(entry: WalkDirectoryEntry): Boolean {
    if (entry.type is WalkDirectoryEntry.Type.Symlink) return true
    when (entry) {
      is WalkDirectoryEntryPosix -> {
        val permissions = checkNotNull(entry.permissions) { "Missing POSIX permissions for ${entry.path}" }
        val mask = permissions.mask
        val isDirectory = entry.type is WalkDirectoryEntry.Type.Directory
        updatePosixOwnerAccess(entry.path, mask, isDirectory)
        return !isDirectory || (mask and POSIX_OWNER_RX_MASK) == POSIX_OWNER_RX_MASK
      }
      is WalkDirectoryEntryWindows -> {
        if (entry.attributes?.isReadOnly == true) clearWindowsReadOnly(entry.path)
        return true
      }
    }
  }

  /** Opens each directory at [path] before it lists the children, so a directory without read or search access gets opened too. */
  private suspend fun grantOwnerAccessTopDown(eel: EelApi, path: EelPath) {
    val info = eel.fs.stat(path)
      .symlinkPolicy(EelFileSystemApi.SymlinkPolicy.DO_NOT_RESOLVE)
      .getOrThrowFileSystemException()
    if (!grantFileInfoAccess(path, info)) return
    val entries = eel.fs.listDirectoryWithAttrs(path)
      .symlinkPolicy(EelFileSystemApi.SymlinkPolicy.DO_NOT_RESOLVE)
      .getOrThrowFileSystemException()
    for ((name, childInfo) in entries) {
      val childPath = path.getChild(name)
      if (childInfo.type is EelFileInfo.Type.Directory) {
        grantOwnerAccessTopDown(eel, childPath)
      }
      else {
        grantFileInfoAccess(childPath, childInfo)
      }
    }
  }

  /** Gives the owner read and write access to [path] from [info]. Returns `true` if [info] names a directory. */
  private suspend fun grantFileInfoAccess(path: EelPath, info: EelFileInfo): Boolean {
    if (info.type !is EelFileInfo.Type.Directory && info.type !is EelFileInfo.Type.Regular && info.type !is EelFileInfo.Type.Other) {
      return false
    }
    val isDirectory = info.type is EelFileInfo.Type.Directory
    when (info) {
      is EelPosixFileInfo -> {
        updatePosixOwnerAccess(path, posixMask(info.permissions), isDirectory)
      }
      is EelWindowsFileInfo -> {
        if (info.permissions.isReadOnly) clearWindowsReadOnly(path)
      }
    }
    return isDirectory
  }

  private suspend fun updatePosixOwnerAccess(path: EelPath, mask: Int, isDirectory: Boolean) {
    val isExecutable = isDirectory || (mask and POSIX_ANY_EXECUTE_MASK) != 0
    val required = if (isExecutable) POSIX_OWNER_RWX_MASK else POSIX_OWNER_RW_MASK
    if ((mask and required) != required) {
      val updated = posixPermissions(mask or required)
      runInterruptible(Dispatchers.IO) {
        Files.setPosixFilePermissions(path.asNioPath(), updated)
      }
    }
  }

  private fun posixPermissions(mask: Int): Set<PosixFilePermission> {
    val permissions = EnumSet.noneOf(PosixFilePermission::class.java)
    if ((mask and 0x100) != 0) permissions.add(PosixFilePermission.OWNER_READ)
    if ((mask and 0x80) != 0) permissions.add(PosixFilePermission.OWNER_WRITE)
    if ((mask and 0x40) != 0) permissions.add(PosixFilePermission.OWNER_EXECUTE)
    if ((mask and 0x20) != 0) permissions.add(PosixFilePermission.GROUP_READ)
    if ((mask and 0x10) != 0) permissions.add(PosixFilePermission.GROUP_WRITE)
    if ((mask and 0x8) != 0) permissions.add(PosixFilePermission.GROUP_EXECUTE)
    if ((mask and 0x4) != 0) permissions.add(PosixFilePermission.OTHERS_READ)
    if ((mask and 0x2) != 0) permissions.add(PosixFilePermission.OTHERS_WRITE)
    if ((mask and 0x1) != 0) permissions.add(PosixFilePermission.OTHERS_EXECUTE)
    return permissions
  }

  private fun posixMask(permissions: EelPosixFileInfo.Permissions): Int {
    if (permissions is EelPosixFileInfoImpl.Permissions) return permissions.mask
    var mask = 0
    if (permissions.otherCanExecute) mask = mask or 0x1
    if (permissions.otherCanWrite) mask = mask or 0x2
    if (permissions.otherCanRead) mask = mask or 0x4
    if (permissions.groupCanExecute) mask = mask or 0x8
    if (permissions.groupCanWrite) mask = mask or 0x10
    if (permissions.groupCanRead) mask = mask or 0x20
    if (permissions.ownerCanExecute) mask = mask or 0x40
    if (permissions.ownerCanWrite) mask = mask or 0x80
    if (permissions.ownerCanRead) mask = mask or 0x100
    return mask
  }

  private suspend fun clearWindowsReadOnly(path: EelPath) {
    runInterruptible(Dispatchers.IO) {
      Files.setAttribute(path.asNioPath(), "dos:readonly", false, LinkOption.NOFOLLOW_LINKS)
    }
  }

  /**
   * Moves the tree at [source] into [target] as [extract] describes.
   * Before the function deletes an entry of [target], it gives the owner read and write access in the tree at that entry.
   */
  private suspend fun merge(eel: EelApi, source: Path, target: Path) {
    val sourceEntries = eel.fs.listDirectoryWithAttrs(source.asEelPath())
      .symlinkPolicy(EelFileSystemApi.SymlinkPolicy.DO_NOT_RESOLVE)
      .getOrThrowFileSystemException()
    if (sourceEntries.isEmpty()) return
    val targetEntries = eel.fs.listDirectoryWithAttrs(target.asEelPath())
      .symlinkPolicy(EelFileSystemApi.SymlinkPolicy.DO_NOT_RESOLVE)
      .getOrThrowFileSystemException()
      .toMap()
    for ((name, sourceInfo) in sourceEntries) {
      val entry = source.resolve(name)
      val destination = target.resolve(name)
      val destinationInfo = targetEntries[name]
      if (sourceInfo.type is EelFileInfo.Type.Directory && destinationInfo?.type is EelFileInfo.Type.Directory) {
        merge(eel, entry, destination)
      }
      else {
        if (destinationInfo != null) {
          when (destinationInfo.type) {
            is EelFileInfo.Type.Directory -> grantOwnerAccess(eel, destination.asEelPath())
            is EelFileInfo.Type.Regular, is EelFileInfo.Type.Other -> grantFileInfoAccess(destination.asEelPath(), destinationInfo)
            else -> Unit
          }
          runInterruptible(Dispatchers.IO) { EelFileUtils.deleteRecursively(destination) }
        }
        runInterruptible(Dispatchers.IO) { Files.move(entry, destination) }
      }
    }
  }

  /** Returns the only entry of [staged] that is not in [IGNORED_ROOT_ENTRIES]. The entry must be a directory. */
  private fun singleRoot(archive: Path, staged: Path): Path {
    val roots = staged.listDirectoryEntries().filter { it.name !in IGNORED_ROOT_ENTRIES }
    check(roots.size == 1) { "Expected exactly one top-level entry in $archive, got: ${roots.map { it.name }.sorted().joinToString()}" }
    val root = roots.single()
    check(Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) { "Expected a directory at $root" }
    return root
  }
}
