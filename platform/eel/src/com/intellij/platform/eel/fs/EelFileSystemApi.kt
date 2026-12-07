// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.eel.fs

import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.EelResult
import com.intellij.platform.eel.EelUserInfo
import com.intellij.platform.eel.EelUserPosixInfo
import com.intellij.platform.eel.EelUserWindowsInfo
import com.intellij.platform.eel.GeneratedBuilder
import com.intellij.platform.eel.ReadResult
import com.intellij.platform.eel.channels.EelDelicateApi
import com.intellij.platform.eel.fs.EelFileSystemApi.StatError
import com.intellij.platform.eel.fs.EelFileSystemPosixApi.CreateSymbolicLinkError
import com.intellij.platform.eel.fs.EelFileSystemPosixApi.SymbolicLinkTarget
import com.intellij.platform.eel.path.EelPath
import kotlinx.coroutines.flow.Flow
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.CheckReturnValue
import java.nio.ByteBuffer

@get:ApiStatus.Internal
val EelFileSystemApi.pathSeparator: String
  get() = when (descriptor.osFamily) {
    EelOsFamily.Posix -> ":"
    EelOsFamily.Windows -> ";"
  }

@get:ApiStatus.Internal
val EelFileSystemApi.separator: Char
  get() = when (descriptor.osFamily) {
    EelOsFamily.Posix -> '/'
    EelOsFamily.Windows -> '\\'
  }

@ApiStatus.Internal
fun EelDescriptor.getPath(string: String): EelPath {
  return EelPath.parse(string, this)
}

@ApiStatus.Internal
fun EelFileSystemApi.getPath(string: String): EelPath {
  return EelPath.parse(string, descriptor)
}

@ApiStatus.Internal
interface LocalEelFileSystemApi : EelFileSystemApi

// TODO Integrate case-(in)sensitiveness into the interface. See "Case Sensitivity" in docs/internal/api-design.md.
// The answer is a directory attribute today, `EelFileInfo.Type.Directory.sensitivity`; a flag on the descriptor
// would be wrong, because a case-sensitive ext4 directory and a case-insensitive mount of an NTFS drive at
// `/mnt/c` may live in one environment. Open: what `move` does when source and target differ only by case,
// which spelling `PathChange.path` carries, and whether `search` gains a case-matching option.

/**
 * Low-level access to the file system of the environment this [com.intellij.platform.eel.EelApi] is bound to.
 *
 * It provides low-level I/O — open, read, write, stat — as well as batched operations. A batched operation lets the implementation
 * make many system calls on its side and stream the results back as a flow. That avoids one request per file, saving round-trips to
 * the environment. For example, [listDirectoryWithAttrs] streams a directory's entries with their attributes, [readFile] reads a whole
 * file's content, and [EelPrefetchApi] streams entire directory trees — each in a single call. Against a remote IJent this can
 * turn O(N) round-trips into one RPC, crucial for bulk traversals such as scanning and indexing projects and libraries.
 *
 * It is also the engine behind routed NIO `Path`s: for a non-local environment the platform's routing `FileSystemProvider` implements
 * its operations on top of this API, so ordinary `java.nio.file.Files` calls on such a path execute here. The legacy `java.io.File`
 * API is routed through the same NIO layer by the JetBrains Runtime, so even `File`-based code reaches this API indirectly for WSL and
 * Dev Container paths.
 *
 * Because it is reached mostly through those standard Java APIs, it is currently an internal, less-polished surface rather than
 * something to call directly.
 *
 * Operations report failures as typed [EelResult] errors rather than throwing, and take and return [EelPath]s within the environment.
 * [EelFileSystemPosixApi] and [EelFileSystemWindowsApi] add the OS-family-specific surface.
 */
@ApiStatus.Internal
interface EelFileSystemApi {

  /**
   * There's a duplication of methods because [user] is required for checking file permissions correctly, but also it can be required
   * in other cases outside the filesystem.
   */
  val user: EelUserInfo

  val descriptor: EelDescriptor

  /**
   * Returns names of files in a directory. If [path] is a symlink, it will be resolved, but no symlinks are resolved among children.
   *  TODO Return the names read before a failure together with the error, as [walkDirectory] does. Today a directory that
   *   disappears during the listing yields no names at all.
   */
  @CheckReturnValue
  suspend fun listDirectory(path: EelPath): EelResult<
    Collection<String>,
    ListDirectoryError>

  /**
   * Returns names of files in a directory and the attributes of the corresponding files.
   * If `path` is a symlink, it will be resolved regardless of `symlinkPolicy`.
   *  TODO Is it an expected behaviour?
   *
   * `symlinkPolicy` controls resolution of symlinks among children.
   *  TODO The behaviour is different from resolveSymlinks in [stat]. To be fixed.
   *  TODO Return the entries read before a failure together with the error, as [walkDirectory] does.
   */
  @CheckReturnValue
  @Deprecated("Use the method with the builder")
  suspend fun listDirectoryWithAttrs(
    path: EelPath,
    symlinkPolicy: SymlinkPolicy,
  ): EelResult<
    Collection<Pair<String, EelFileInfo>>,
    ListDirectoryError>

  /**
   * Returns names of files in a directory and the attributes of the corresponding files.
   * If `path` is a symlink, it will be resolved regardless of `symlinkPolicy`.
   *  TODO Is it an expected behaviour?
   *
   * `symlinkPolicy` controls resolution of symlinks among children.
   *  TODO The behaviour is different from resolveSymlinks in [stat]. To be fixed.
   *  TODO Return the entries read before a failure together with the error, as [walkDirectory] does.
   */
  @CheckReturnValue
  suspend fun listDirectoryWithAttrs(@GeneratedBuilder args: ListDirectoryWithAttrsArgs): EelResult<
    Collection<Pair<String, EelFileInfo>>,
    ListDirectoryError> =
    listDirectoryWithAttrs(path = args.path, symlinkPolicy = args.symlinkPolicy)

  interface ListDirectoryWithAttrsArgs {
    val path: EelPath
    val symlinkPolicy: SymlinkPolicy get() = SymlinkPolicy.DO_NOT_RESOLVE
  }

  @Suppress("unused")
  sealed interface ListDirectoryError : EelFsError {
    interface DoesNotExist : ListDirectoryError, EelFsError.DoesNotExist
    interface PermissionDenied : ListDirectoryError, EelFsError.PermissionDenied
    interface NotDirectory : ListDirectoryError, EelFsError.NotDirectory
    interface Other : ListDirectoryError, EelFsError.Other
  }

  sealed interface CreateDirectoryError : EelFsError {
    interface DirAlreadyExists : CreateDirectoryError, EelFsError.AlreadyExists
    interface FileAlreadyExists : CreateDirectoryError, EelFsError.AlreadyExists
    interface ParentNotFound : CreateDirectoryError, EelFsError.DoesNotExist
    interface PermissionDenied : CreateDirectoryError, EelFsError.PermissionDenied
    interface Other : CreateDirectoryError, EelFsError.Other
  }

  /**
   * Resolves all symlinks in the path. Corresponds to realpath(3) on Unix and GetFinalPathNameByHandle on Windows.
   */
  @CheckReturnValue
  suspend fun canonicalize(path: EelPath): EelResult<
    EelPath,
    CanonicalizeError>

  sealed interface CanonicalizeError : EelFsError {
    interface DoesNotExist : CanonicalizeError, EelFsError.DoesNotExist
    interface PermissionDenied : CanonicalizeError, EelFsError.PermissionDenied
    interface NotDirectory : CanonicalizeError, EelFsError.NotDirectory
    interface NotFile : CanonicalizeError, EelFsError.NotFile
    interface Other : CanonicalizeError, EelFsError.Other
  }

  /**
   * Similar to stat(2) and lstat(2). `symlinkPolicy` has an impact only on [EelFileInfo.type] if `path` points on a symlink.
   *  TODO The behaviour of [SymlinkPolicy] here contradicts [listDirectoryWithAttrs], which resolves `path` whatever the
   *   policy says. No owner has chosen the single semantics yet.
   */
  @CheckReturnValue
  @Deprecated("Use the method with the builder")
  suspend fun stat(path: EelPath, symlinkPolicy: SymlinkPolicy): EelResult<EelFileInfo, StatError>

  /**
   * Similar to stat(2) and lstat(2). `symlinkPolicy` has an impact only on [EelFileInfo.type] if `path` points on a symlink.
   *  TODO The behaviour of [SymlinkPolicy] here contradicts [listDirectoryWithAttrs]. See the note on the overload above.
   */
  @CheckReturnValue
  suspend fun stat(@GeneratedBuilder args: StatArgs): EelResult<EelFileInfo, StatError> =
    stat(path = args.path, symlinkPolicy = args.symlinkPolicy)

  interface StatArgs {
    val path: EelPath
    val symlinkPolicy: SymlinkPolicy get() = SymlinkPolicy.DO_NOT_RESOLVE
  }

  /**
   * Defines the behavior of FS operations on symbolic links
   */
  enum class SymlinkPolicy {
    /**
     * Leaves symlinks unresolved.
     * This option makes the operation a bit more efficient if it is not interested in symlinks.
     */
    DO_NOT_RESOLVE,

    /**
     * Resolves a symlink and returns the information about the target of the symlink,
     * But does not perform anything on the target of the symlink itself.
     */
    JUST_RESOLVE,

    /**
     * Resolves a symlink, follows it, and performs the required operation on target.
     */
    RESOLVE_AND_FOLLOW,
  }

  sealed interface StatError : EelFsError {
    interface DoesNotExist : StatError, EelFsError.DoesNotExist
    interface PermissionDenied : StatError, EelFsError.PermissionDenied
    interface NotDirectory : StatError, EelFsError.NotDirectory
    interface NotFile : StatError, EelFsError.NotFile
    interface Other : StatError, EelFsError.Other
  }

  /**
   * On Unix return true if both paths have the same inode.
   * On Windows some heuristics are used, for more details see https://docs.rs/same-file/1.0.6/same_file/
   */
  @CheckReturnValue
  suspend fun sameFile(source: EelPath, target: EelPath): EelResult<
    Boolean,
    SameFileError>

  sealed interface SameFileError : EelFsError {
    interface DoesNotExist : SameFileError, EelFsError.DoesNotExist
    interface PermissionDenied : SameFileError, EelFsError.PermissionDenied
    interface NotDirectory : SameFileError, EelFsError.NotDirectory
    interface NotFile : SameFileError, EelFsError.NotFile
    interface Other : SameFileError, EelFsError.Other
  }

  /**
   * Opens the file only for reading.
   *
   * In many cases [readFile] suits better than [openForReading].
   */
  @CheckReturnValue
  suspend fun openForReading(@GeneratedBuilder args: OpenForReadingArgs): EelResult<
    EelOpenedFile.Reader,
    FileReaderError>

  interface OpenForReadingArgs {
    val path: EelPath

    /**
     * When specified, data from the file MAY be written into this buffer.
     * [ByteBuffer.position] and [ByteBuffer.limit] are always changed.
     * The buffer is prepared for reading after the call,
     * so the caller SHOULD NOT call [ByteBuffer.flip] after calling [openForReading].
     *
     * If some data is written into this buffer,
     * the first call of [EelOpenedFile.Reader.read] reads the data following this buffer.
     */
    @EelDelicateApi
    val readFirstChunkInto: ByteBuffer? get() = null

    /**
     * When specified, the implementation closes its internal file descriptor
     * as soon as it internally reaches the end of the file.
     *
     * There are two ways to figure out if the file is closed after calling [openForReading] or [EelOpenedFile.Reader.read]
     * * By calling [EelOpenedFile.Reader.read], which implies an additional system call or an RPC call.
     * * By checking inexpensive but unreliable [EelOpenedFile.isClosed].
     */
    @EelDelicateApi
    val autoCloseAfterLastChunk: Boolean get() = false

    /**
     * When enabled, the implementation closes its internal file descriptor as soon as a read reaches the end of the file.
     * It reopens the file and restores the cursor position if the caller uses the file again.
     * This differs from [autoCloseAfterLastChunk], which closes the descriptor and never reopens the file.
     *
     * `null` means that the caller did not specify the behavior, so the implementation uses its own default.
     */
    @EelDelicateApi
    val autoCloseAfterEof: Boolean? get() = null

    /**
     * An optimization suitable for reading into memory.
     * It allows aborting the reading fast if the whole file content
     * won't fit into some buffer.
     *
     * If it happens, [readFile] returns [FileReaderError.FileBiggerThanRequested].
     */
    @EelDelicateApi
    val closeImmediatelyIfFileBiggerThan: Long? get() = null
  }

  sealed interface FileReaderError : EelFsError {
    interface AlreadyExists : FileReaderError, EelFsError.AlreadyExists
    interface DoesNotExist : FileReaderError, EelFsError.DoesNotExist
    interface PermissionDenied : FileReaderError, EelFsError.PermissionDenied
    interface NotDirectory : FileReaderError, EelFsError.NotDirectory
    interface NotFile : FileReaderError, EelFsError.NotFile

    /** See [com.intellij.platform.eel.fs.EelFileSystemApi.OpenForReadingArgs.closeImmediatelyIfFileBiggerThan] */
    interface FileBiggerThanRequested : FileReaderError

    interface Other : FileReaderError, EelFsError.Other
  }

  /**
   * Fully or partially reads the file.
   *
   * Although it's possible to implement file reading with [openForReading],
   * this function is optimized and covered with tests.
   *
   * The returned [ReadFileResult.bytes] is prepared for reading.
   */
  suspend fun readFile(@GeneratedBuilder args: ReadFileArgs): EelResult<ReadFileResult, FileReaderError>

  interface ReadFileArgs {
    val path: EelPath

    /**
     * Maximal number of bytes to read.
     */
    val limit: Int? get() = null

    /**
     * If this flag is set, the implementation checks the file size before trying to read data,
     * and if the file is certainly bigger than [limit], no data is read.
     */
    @EelDelicateApi
    val failFastIfBeyondLimit: Boolean get() = false

    /**
     * Use some specific buffer for reading files instead of creating a temporary buffer.
     *
     * The implementation MAY use only a fraction of this buffer for invoking a single system or RPC call.
     *
     * The buffer is ready for reading, no need to call `flip`.
     */
    @EelDelicateApi
    val buffer: ByteBuffer? get() = null

    /**
     * If this flag is set and [buffer] is specified, the implementation reads the whole
     * file into [buffer] and [ReadFileResult.bytes] contains a reference to [buffer]. However, if the file size is greater than the capacity of the buffer, the implementation returns a different buffer.
     *
     * If [buffer] is not specified, the value of the flag is ignored.
     */
    @EelDelicateApi
    val mayReturnSameBuffer: Boolean get() = true
  }

  interface ReadFileResult {
    /**
     * It's ready for reading, the position and the limit are already set.
     */
    val bytes: ByteBuffer


    /**
     * `true` if [bytes] contains the whole file, `false` only if the part of the file.
     */
    val fullyRead: Boolean
  }

  interface WalkDirectoryOptions {
    /**
     * Path to the directory that is to be traversed. If the path is not a directory, WalkDirectory will still yield just the file itself.
     */
    val path: EelPath

    /**
     * maxDepth parameter specifies how many levels deep to traverse within the given directory. A negative depth (the default is -1) means
     * the entire directory will be traversed without any depth limit. Depth of 0 will just return the directory itself.
     *
     * Example for depth = 1:
     * ```
     * a/
     * |- b/
     * |  |- c
     * |  |- d
     * |- e
     * ```
     * Returned:
     * ```
     * a
     * a/b
     * a/e
     * ```
     */
    val maxDepth: Int get() = -1

    /**
     * The default is DFS.
     */
    val traversalOrder: WalkDirectoryTraversalOrder get() = WalkDirectoryTraversalOrder.DFS

    /**
     * The default is RANDOM.
     */
    val entryOrder: WalkDirectoryEntryOrder get() = WalkDirectoryEntryOrder.RANDOM

    /**
     * Yield permissions, timestamps, and attributes. Default is false.
     */
    val readMetadata: Boolean get() = false

    /**
     * Default is true.
     */
    val yieldRegularFiles: Boolean get() = true

    /**
     * Default is true.
     */
    val yieldSymlinks: Boolean get() = true

    /**
     * Default is true.
     */
    val yieldDirectories: Boolean get() = true

    /**
     * Default is true.
     */
    val yieldOtherFileTypes: Boolean get() = true

    /**
     * Yield hash of the regular file's contents. Contents are hashed using xxHash. Default is false.
     */
    val fileContentsHash: Boolean get() = false

    enum class WalkDirectoryTraversalOrder {
      /**
       * Breadth-first traversal.
       * ```
       * a/
       * |- b/
       * |  |- c
       * |  |- d
       * |- e
       * ```
       * Returned:
       * ```
       * a
       * a/b
       * a/e
       * a/b/c
       * a/b/d
       * ```
       */
      BFS,

      /**
       * Depth-first traversal, where directory entries are yielded in order they are encountered.
       * If you do not care for the manner of traversal, this is the preferable option.
       * ```
       * a/
       * |- b/
       * |  |- c
       * |  |- d
       * |- e
       * ```
       * Returned:
       * ```
       * a
       * a/b
       * a/b/c
       * a/b/d
       * a/e
       * ```
       */
      DFS
    }

    enum class WalkDirectoryEntryOrder {
      /**
       * Yield directory entries in order in which they appear on the file system.
       * If you do not care for the order of the files, this is the preferable option.
       */
      RANDOM,

      /**
       * Yield directory entries in alphabetical order.
       */
      ALPHABETICAL
    }
  }

  /**
   * Traverses given directory, yielding directory entries, including the target directory.
   *
   * Default walkDirectory options are to traverse in a DFS manner, yield entries in a random order, yielding all file types, and to not
   * yield metadata and file hash.
   */
  @CheckReturnValue
  suspend fun walkDirectory(@GeneratedBuilder options: WalkDirectoryOptions): Flow<WalkDirectoryEntryResult>

  sealed interface WalkDirectoryError : EelFsError {
    interface Other : WalkDirectoryError, EelFsError.Other
    interface DoesNotExist : WalkDirectoryError, EelFsError.DoesNotExist
    interface PermissionDenied : WalkDirectoryError, EelFsError.PermissionDenied
  }

  /**
   * Streaming write sends chunks continuously and reports the total number of bytes written only at the end.
   * It is guaranteed that all chunks will be written completely, otherwise there is an error.
   * Data is written from the beginning of the file, unless the file is opened in append mode.
   * This method is highly preferable over [EelOpenedFile.Writer.write] when writing a lot of data to a remote file.
   *
   * [chunks] Chunks of data to be written to the file
   */
  @CheckReturnValue
  suspend fun streamingWrite(chunks: Flow<ByteBuffer>, targetFileOpenOptions: WriteOptions): StreamingWriteResult

  sealed interface StreamingWriteError : EelFsError {
    interface DoesNotExist : StreamingWriteError, EelFsError.DoesNotExist
    interface AlreadyExists : StreamingWriteError, EelFsError.AlreadyExists
    interface PermissionDenied : StreamingWriteError, EelFsError.PermissionDenied
    interface NotFile : StreamingWriteError, EelFsError.NotFile
    interface NotEnoughSpace : StreamingWriteError, EelFsError.NotEnoughSpace
    interface Other : StreamingWriteError, EelFsError.Other
  }

  /**
   * Streaming read will read from the beginning until the end of the file, otherwise there is an error.
   * It is not guaranteed that each chunk is the same size.
   * This method is highly preferable over [EelOpenedFile.Reader.read] when reading a lot of data from a remote file.
   */
  @CheckReturnValue
  suspend fun streamingRead(path: EelPath): Flow<StreamingReadResult>

  sealed interface StreamingReadError : EelFsError {
    interface DoesNotExist : StreamingReadError, EelFsError.DoesNotExist
    interface PermissionDenied : StreamingReadError, EelFsError.PermissionDenied
    interface NotFile : StreamingReadError, EelFsError.NotFile
    interface Other : StreamingReadError, EelFsError.Other
  }

  /**
   * Opens the file only for writing
   */
  @CheckReturnValue
  suspend fun openForWriting(
    @GeneratedBuilder options: WriteOptions,
  ): EelResult<
    EelOpenedFile.Writer,
    FileWriterError>

  sealed interface WriteOptions {
    val path: EelPath
    val append: Boolean get() = false
    val truncateExisting: Boolean get() = true
    val creationMode: FileWriterCreationMode get() = FileWriterCreationMode.ALLOW_CREATE

    /** Creates missing parent directories before opening the file. */
    val createParents: Boolean get() = false

    interface Builder {
      /**
       * Whether to append new data to the end of file.
       * Default: `false`
       */
      fun append(v: Boolean): Builder

      /**
       * Whether to remove contents from the existing file.
       * Default: `false`
       */
      fun truncateExisting(v: Boolean): Builder

      /**
       * Defines the behavior if the written file does not exist
       * Default: [FileWriterCreationMode.ONLY_OPEN_EXISTING]
       */
      fun creationMode(v: FileWriterCreationMode): Builder

      /** Creates missing parent directories before opening the file. The default is `false`. */
      fun createParents(v: Boolean): Builder

      fun build(): WriteOptions
    }

    companion object {
      fun Builder(path: EelPath): Builder = WriteOptionsImpl2(path)
    }
  }

  enum class FileWriterCreationMode {
    ALLOW_CREATE, ONLY_CREATE, ONLY_OPEN_EXISTING,
  }

  sealed interface FileWriterError : EelFsError {
    interface DoesNotExist : FileWriterError, EelFsError.DoesNotExist
    interface AlreadyExists : FileWriterError, EelFsError.AlreadyExists
    interface PermissionDenied : FileWriterError, EelFsError.PermissionDenied
    interface NotDirectory : FileWriterError, EelFsError.NotDirectory
    interface NotFile : FileWriterError, EelFsError.NotFile
    interface Other : FileWriterError, EelFsError.Other
  }

  @CheckReturnValue
  suspend fun openForReadingAndWriting(@GeneratedBuilder options: WriteOptions): EelResult<EelOpenedFile.ReaderWriter, FileWriterError>

  @CheckReturnValue
  suspend fun delete(path: EelPath, recursive: Boolean): EelResult<Unit, DeleteError>

  sealed interface DeleteError : EelFsError {
    interface DoesNotExist : DeleteError, EelFsError.DoesNotExist
    interface DirNotEmpty : DeleteError, EelFsError.DirNotEmpty
    interface PermissionDenied : DeleteError, EelFsError.PermissionDenied

    /**
     * Thrown only when `followLinks` is specified for [delete]
     */
    interface UnresolvedLink : DeleteError
    interface Other : DeleteError, EelFsError.Other
  }

  @CheckReturnValue
  suspend fun copy(@GeneratedBuilder options: CopyOptions): EelResult<Unit, CopyError>

  sealed interface CopyOptions {
    val source: EelPath
    val target: EelPath
    val copyRecursively: Boolean get() = false
    val replaceExisting: Boolean get() = false
    val preserveAttributes: Boolean get() = false
    val interruptible: Boolean get() = false
    val followLinks: Boolean get() = false

    interface Builder {
      /**
       * Relevant for copying directories.
       * [copyRecursively] indicates whether the directory should be copied recursively.
       * If `false`, then only the directory itself is copied, resulting in an empty directory located at the target path
       */
      fun copyRecursively(v: Boolean): Builder

      fun replaceExisting(v: Boolean): Builder

      fun preserveAttributes(v: Boolean): Builder

      fun interruptible(v: Boolean): Builder

      fun followLinks(v: Boolean): Builder

      fun build(): CopyOptions
    }

    companion object {
      fun Builder(source: EelPath, target: EelPath): Builder = CopyOptionsImpl2(source, target)
    }
  }

  sealed interface CopyError : EelFsError {
    interface SourceDoesNotExist : CopyError, EelFsError.DoesNotExist
    interface TargetAlreadyExists : CopyError, EelFsError.AlreadyExists
    interface PermissionDenied : CopyError, EelFsError.PermissionDenied
    interface NotEnoughSpace : CopyError, EelFsError.NotEnoughSpace
    interface NameTooLong : CopyError, EelFsError.NameTooLong
    interface ReadOnlyFileSystem : CopyError, EelFsError.ReadOnlyFileSystem
    interface FileSystemError : CopyError, EelFsError.Other
    interface TargetDirNotEmpty : CopyError, EelFsError.DirNotEmpty
    interface Other : CopyError, EelFsError.Other
  }

  enum class ReplaceExistingDuringMove {
    REPLACE_EVERYTHING,

    /** For compatibility with Java NIO. */
    DO_NOT_REPLACE_DIRECTORIES,

    DO_NOT_REPLACE,
  }

  @CheckReturnValue
  @Deprecated("Use the method with the builder")
  suspend fun move(
    source: EelPath,
    target: EelPath,
    replaceExisting: ReplaceExistingDuringMove,
    followLinks: Boolean,
  ): EelResult<Unit, MoveError>

  @CheckReturnValue
  suspend fun move(@GeneratedBuilder args: MoveArgs): EelResult<Unit, MoveError> =
    move(source = args.source, target = args.target, replaceExisting = args.replaceExisting, followLinks = args.followLinks)

  interface MoveArgs {
    val source: EelPath
    val target: EelPath
    val replaceExisting: ReplaceExistingDuringMove get() = ReplaceExistingDuringMove.REPLACE_EVERYTHING
    val followLinks: Boolean get() = false
  }

  sealed interface MoveError : EelFsError {
    interface SourceDoesNotExist : MoveError, EelFsError.DoesNotExist
    interface TargetAlreadyExists : MoveError, EelFsError.AlreadyExists
    interface TargetIsDirectory : MoveError, EelFsError.AlreadyExists
    interface PermissionDenied : MoveError, EelFsError.PermissionDenied
    interface NameTooLong : MoveError, EelFsError.NameTooLong
    interface ReadOnlyFileSystem : MoveError, EelFsError.ReadOnlyFileSystem
    interface FileSystemError : MoveError, EelFsError.Other
    interface Other : MoveError, EelFsError.Other
  }

  /**
   * Time passed since Jan 1, 1970, 00:00.
   * [nanoseconds] represent the amount of time passed since the last _second_, i.e., they are never bigger than 999,999,999.
   */
  interface TimeSinceEpoch {
    val seconds: ULong
    val nanoseconds: UInt
  }

  interface ChangeAttributesOptions {
    val path: EelPath
    val accessTime: TimeSinceEpoch? get() = null
    val modificationTime: TimeSinceEpoch? get() = null
    val permissions: EelFileInfo.Permissions? get() = null

    @Deprecated("Use generated builder instead")
    interface Builder {
      fun permissions(permissions: EelFileInfo.Permissions): Builder
      fun modificationTime(duration: TimeSinceEpoch): Builder
      fun accessTime(duration: TimeSinceEpoch): Builder

      fun build(): ChangeAttributesOptions
    }

    companion object {
      @Deprecated("Use generated builder instead")
      fun Builder(): Builder = ChangeAttributesOptionsImpl2()
    }
  }

  sealed interface ChangeAttributesError : EelFsError {
    interface SourceDoesNotExist : ChangeAttributesError, EelFsError.DoesNotExist
    interface PermissionDenied : ChangeAttributesError, EelFsError.PermissionDenied
    interface NameTooLong : ChangeAttributesError, EelFsError.NameTooLong
    interface Other : ChangeAttributesError, EelFsError.Other
  }

  @CheckReturnValue
  @Deprecated("Use the method with the builder")
  suspend fun changeAttributes(path: EelPath, options: ChangeAttributesOptions): EelResult<Unit, ChangeAttributesError>

  @CheckReturnValue
  suspend fun changeAttributes(@GeneratedBuilder args: ChangeAttributesOptions): EelResult<Unit, ChangeAttributesError> =
    changeAttributes(path = args.path, options = args)

  @CheckReturnValue
  suspend fun createTemporaryDirectory(@GeneratedBuilder options: CreateTemporaryEntryOptions): EelResult<
    EelPath,
    CreateTemporaryEntryError>

  @CheckReturnValue
  suspend fun createTemporaryFile(@GeneratedBuilder options: CreateTemporaryEntryOptions): EelResult<EelPath, CreateTemporaryEntryError>

  interface CreateTemporaryEntryOptions {
    val prefix: String get() = ""
    val suffix: String get() = ""
    val deleteOnExit: Boolean get() = false
    val parentDirectory: EelPath? get() = null

    interface Builder {
      fun prefix(prefix: String): Builder
      fun suffix(suffix: String): Builder
      fun deleteOnExit(deleteOnExit: Boolean): Builder
      fun parentDirectory(parentDirectory: EelPath?): Builder
      fun build(): CreateTemporaryEntryOptions
    }

    companion object {
      fun Builder(): Builder = CreateTemporaryEntryOptionsImpl2()
    }
  }

  sealed interface CreateTemporaryEntryError : EelFsError {
    interface NotDirectory : CreateTemporaryEntryError, EelFsError.NotDirectory
    interface PermissionDenied : CreateTemporaryEntryError, EelFsError.PermissionDenied
    interface Other : CreateTemporaryEntryError, EelFsError.Other
  }

  companion object Arguments {
    @JvmStatic
    fun timeSinceEpoch(seconds: ULong, nanos: UInt): TimeSinceEpoch = TimeSinceEpochImpl(seconds, nanos)
  }

  /**
   * Returns information about a logical disk that contains [path].
   */
  @CheckReturnValue
  suspend fun getDiskInfo(path: EelPath): EelResult<DiskInfo, DiskInfoError>

  interface DiskInfo {
    /**
     * Total capacity of a logical disk.
     * If more than [ULong.MAX_VALUE] available, then the returned value is [ULong.MAX_VALUE]
     */
    val totalSpace: ULong

    /**
     * The number of available bytes on a logical disk.
     * If more than [ULong.MAX_VALUE] available, then the returned value is [ULong.MAX_VALUE]
     */
    val availableSpace: ULong
  }

  sealed interface DiskInfoError : EelFsError {
    interface PathDoesNotExists : DiskInfoError, EelFsError.DoesNotExist
    interface PermissionDenied : DiskInfoError, EelFsError.PermissionDenied
    interface NameTooLong : DiskInfoError, EelFsError.NameTooLong
    interface Other : DiskInfoError, EelFsError.Other
  }

  /**
   * Subscribes to a file watcher to receive file change events.
   *
   * @return A flow emitting [PathChange] instances that indicate the path and type of change.
   *         Each path is an absolute path on the target system (container), for example, `/home/myproject/myfile.txt`
   */
  @Throws(UnsupportedOperationException::class)
  suspend fun watchChanges(): Flow<PathChange> {
    throw UnsupportedOperationException()
  }

  /**
   * Adds the watched paths from the specified set of file paths. A path is watched till [unwatch] method is explicitly called for it.
   *
   * Use [WatchOptionsBuilder] to construct the watch configuration. Example:
   * ```
   * val flow = eel.fs.addWatchRoots(
   *     WatchOptionsBuilder()
   *         .changeTypes(setOf(EelFileSystemApi.FileChangeType.CHANGED))
   *         .paths(setOf(eelPath))
   *         .build())
   * ```
   *
   * @param watchOptions The options to use for file watching. See [WatchOptions]
   * @return True if the operation was successful.
   */
  @Throws(UnsupportedOperationException::class)
  suspend fun addWatchRoots(@GeneratedBuilder watchOptions: WatchOptions): Boolean {
    throw UnsupportedOperationException()
  }

  /**
   * Unregisters a previously watched path.
   *
   * @param unwatchOptions The options specifying the path to be unwatched. See [UnwatchOptions].
   * @return True if the operation was successful. False if the path hadn't been previously watched or unwatch failed.
   *
   * @throws UnsupportedOperationException if the method isn't implemented for the file system.
   */
  @Throws(UnsupportedOperationException::class)
  suspend fun unwatch(@GeneratedBuilder unwatchOptions: UnwatchOptions): Boolean {
    throw UnsupportedOperationException()
  }

  /**
   * Represents a change detected in a specific path within the file system. It can be a change in the child directory if a recursive
   * watch is enabled.
   *
   * @property path The absolute path in the file system associated with the change.
   *                For example, "/home/user/documents/file.txt".
   * @property type The type of change that occurred. See [FileChangeType],
   */
  interface PathChange {
    val path: String
    val type: FileChangeType
  }

  /**
   * Provides configurations for specifying which file paths should be monitored and what types of file system changes should be watched.
   *
   * @property paths The set of file paths to monitor for changes with additional watch properties. See [WatchedPath]
   * @property changeTypes The types of file system changes to monitor. This is a set of [FileChangeType] values.
   */
  interface WatchOptions {
    val paths: Set<WatchedPath> get() = emptySet()
    val changeTypes: Set<FileChangeType> get() = emptySet()
  }


  /**
   * Represents a file system path being monitored for changes.
   *
   * @property path The file system path being watched.
   * @property recursive Whether the file system changes should be monitored recursively within the specified path.
   * @see [watchChanges]
   */
  class WatchedPath internal constructor(val path: EelPath, val recursive: Boolean) {
    companion object {
      /**
       * Creates a WatchedPath from EelPath with recursive monitoring disabled.
       *
       * @param path the EelPath instance to be converted
       * @return a new *non-recursive* WatchedPath instance created from the provided EelPath.
       */
      fun from(path: EelPath): WatchedPath = WatchedPath(path, false)
    }

    /**
     * @return a `WatchedPath` instance with the same `path` as the current object, but with recursive monitoring enabled.
     */
    fun recursive(): WatchedPath = WatchedPath(path, true)
  }

  /**
   * Represents the options required to unregister a previously watched path in the file system.
   *
   * @property path The file system path to unwatch. Must be specified as an instance of [EelPath].
   * @see [unwatch]
   */
  interface UnwatchOptions {
    val path: EelPath
  }

  /**
   * Represents the type of change that can occur to a file in the file system.
   *
   * - `CREATED`: A file has been created.
   * - `DELETED`: A file has been deleted.
   * - `CHANGED`: A file has been modified (either its content or attributes have changed).
   */
  enum class FileChangeType { CREATED, DELETED, CHANGED }
}


@ApiStatus.Internal
sealed interface EelOpenedFile {
  val path: EelPath

  @CheckReturnValue
  suspend fun close(): EelResult<Unit, CloseError>

  /**
   * This method is to be used for avoiding potentially excessive calls.
   * However, rely on this function with suspicion: the implementation may return `null` whatever happens.
   *
   * Returns:
   * * `true` if the file is closed.
   * * `false` if it's not closed.
   * * `null` if it's not possible to determine if the file is closed without calling any suspending method.
   */
  @EelDelicateApi
  val isClosed: Boolean?

  sealed interface CloseError : EelFsError {
    interface Other : CloseError, EelFsError.Other
  }

  @CheckReturnValue
  suspend fun tell(): EelResult<
    Long,
    TellError>

  sealed interface TellError : EelFsError {
    interface Other : TellError, EelFsError.Other
  }

  @CheckReturnValue
  suspend fun seek(offset: Long, whence: SeekWhence): EelResult<
    Long,
    SeekError>

  sealed interface SeekError : EelFsError {
    interface InvalidValue : SeekError, EelFsError
    interface UnknownFile : SeekError, EelFsError.UnknownFile
    interface Other : SeekError, EelFsError.Other
  }

  enum class SeekWhence {
    START, CURRENT, END,
  }

  /**
   * Similar to `fstat(2)`.
   *
   * Sometimes, the files are inaccessible via [EelFileSystemApi.stat] -- for example, if they are deleted.
   * In this case, one can get the information about the opened file with the use of this function.
   */
  @CheckReturnValue
  suspend fun stat(): EelResult<EelFileInfo, StatError>


  interface Reader : EelOpenedFile {

    /**
     * Reads data from the current position of the file (see [tell])
     *
     * If the remote file is read completely,
     * then this function returns [ReadResult] with [ReadResult.EOF].
     * Otherwise, if there are any data left to read, then it returns [ReadResult.NOT_EOF].
     * See [ReadResult] for usage receipts.
     *
     * This operation modifies the file's cursor, i.e. [tell] may show different results before and after this function is invoked.
     *
     * The implementation MAY read less data than the capacity of the buffer even if it's possible to read the whole requested buffer.
     */
    @CheckReturnValue
    suspend fun read(buf: ByteBuffer): EelResult<ReadResult, ReadError>

    /**
     * Reads data from the position [offset] of the file.
     *
     * This operation does not modify the file's cursor, i.e. [tell] will show the same result before and after this function is invoked.
     *
     * The implementation MAY read less than [offset] bytes even if it's possible to read the whole requested buffer.
     */
    @CheckReturnValue
    suspend fun read(buf: ByteBuffer, offset: Long): EelResult<ReadResult, ReadError>

    sealed interface ReadError : EelFsError {
      interface UnknownFile : ReadError, EelFsError.UnknownFile
      interface InvalidValue : ReadError, EelFsError
      interface Other : ReadError, EelFsError.Other
    }
  }

  interface Writer : EelOpenedFile {
    /**
     * TODO Document
     *
     * The implementation MAY write the part of the [buf] even if it's possible to write the whole buffer.
     */
    @CheckReturnValue
    suspend fun write(buf: ByteBuffer): EelResult<
      Int,
      WriteError>

    /**
     * TODO Document
     *
     * The implementation MAY write the part of the [buf] even if it's possible to write the whole buffer.
     */
    @CheckReturnValue
    suspend fun write(buf: ByteBuffer, pos: Long): EelResult<
      Int,
      WriteError>

    sealed interface WriteError : EelFsError {
      interface InvalidValue : WriteError, EelFsError
      sealed interface ResourceExhausted : WriteError, EelFsError.Other {
        interface DiskQuotaExceeded : ResourceExhausted, EelFsError.Other
        interface FileSizeExceeded : ResourceExhausted, EelFsError.Other
        interface NoSpaceLeft : ResourceExhausted, EelFsError.Other
      }

      interface UnknownFile : WriteError, EelFsError.UnknownFile
      interface Other : WriteError, EelFsError.Other
    }

    @CheckReturnValue
    suspend fun flush(): EelResult<Unit, FlushError>

    sealed interface FlushError : EelFsError {
      interface Other : FlushError, EelFsError.Other
    }

    @CheckReturnValue
    suspend fun truncate(size: Long): EelResult<Unit, TruncateError>

    sealed interface TruncateError : EelFsError {
      interface UnknownFile : TruncateError, EelFsError.UnknownFile
      interface NegativeOffset : TruncateError
      interface OffsetTooBig : TruncateError
      interface ReadOnlyFs : TruncateError, EelFsError.ReadOnlyFileSystem
      interface Other : TruncateError, EelFsError.Other
    }
  }

  interface ReaderWriter : Reader, Writer
}

@ApiStatus.Internal
interface LocalEelFileSystemPosixApi : EelFileSystemPosixApi, LocalEelFileSystemApi

/**
 * POSIX-specific surface of [EelFileSystemApi] (POSIX file info and operations).
 */
@ApiStatus.Internal
interface EelFileSystemPosixApi : EelFileSystemApi {
  override val user: EelUserPosixInfo

  enum class CreateDirAttributePosix {
    // todo
  }

  /**
   *  TODO [attributes] should be a `Collection`, not a `List`: the order of the attributes carries no meaning.
   */
  @CheckReturnValue
  suspend fun createDirectory(path: EelPath, attributes: List<CreateDirAttributePosix>): EelResult<Unit, EelFileSystemApi.CreateDirectoryError>

  @Deprecated("Use the method with the builder")
  @CheckReturnValue
  override suspend fun listDirectoryWithAttrs(
    path: EelPath,
    symlinkPolicy: EelFileSystemApi.SymlinkPolicy,
  ): EelResult<
    Collection<Pair<String, EelPosixFileInfo>>,
    EelFileSystemApi.ListDirectoryError>

  @CheckReturnValue
  override suspend fun listDirectoryWithAttrs(@GeneratedBuilder args: EelFileSystemApi.ListDirectoryWithAttrsArgs): EelResult<
    Collection<Pair<String, EelPosixFileInfo>>,
    EelFileSystemApi.ListDirectoryError> =
    listDirectoryWithAttrs(path = args.path, symlinkPolicy = args.symlinkPolicy)

  @Deprecated("Use the method with the builder")
  @CheckReturnValue
  override suspend fun stat(path: EelPath, symlinkPolicy: EelFileSystemApi.SymlinkPolicy): EelResult<
    EelPosixFileInfo,
    StatError>

  @CheckReturnValue
  override suspend fun stat(@GeneratedBuilder args: EelFileSystemApi.StatArgs): EelResult<EelPosixFileInfo, StatError> =
    stat(path = args.path, symlinkPolicy = args.symlinkPolicy)

  /**
   * Notice that the first argument is the target of the symlink,
   * like in `ln -s` tool, like in `symlink(2)` from LibC, but opposite to `java.nio.file.spi.FileSystemProvider.createSymbolicLink`.
   *
   * Here we provide a way to create symlinks to either relative or absolute location.
   */
  @CheckReturnValue
  suspend fun createSymbolicLink(target: SymbolicLinkTarget, linkPath: EelPath): EelResult<Unit, CreateSymbolicLinkError>

  sealed interface SymbolicLinkTarget {
    companion object {
      @JvmStatic
      fun Absolute(path: EelPath): Absolute {
        return AbsoluteSymbolicLinkTarget(path)
      }

      @JvmStatic
      fun Relative(parts: List<String>): Relative {
        return RelativeSymbolicLinkTarget(parts)
      }
    }

    /**
     * The created link will be pointing to some fixed location on an environment.
     */
    interface Absolute : SymbolicLinkTarget {
      val path: EelPath
    }

    /**
     * The created link will be pointing to a location relative to the path of the **link**.
     * Such symbolic links may be safe to copy even between different machines.
     *
     * Example:
     *
     * Before:
     * ```sh
     * /tmp/d$ ls -l
     * drwxr-xr-x 2 knisht knisht 4096 Dec 24 18:45 d1
     * ```
     * After `createSymbolicLink(Relative("./d1/.."), EelPath.parse("/tmp/d/link"))`:
     * ```sh
     * /tmp/d$ ls -l
     * drwxr-xr-x 2 knisht knisht 4096 Dec 24 18:45 d1
     * lrwxrwxrwx 1 knisht knisht    3 Dec 24 18:43 link -> ./d1/..
     * /tmp/d$ ls -l link2
     * drwxr-xr-x 2 knisht knisht 4096 Dec 24 18:45 d1
     * lrwxrwxrwx 1 knisht knisht    3 Dec 24 18:43 link -> ./d1/..
     * ```
     */
    interface Relative : SymbolicLinkTarget {
      val reference: List<String>
    }
  }

  sealed interface CreateSymbolicLinkError : EelFsError {
    /**
     * Example: `createSymbolicLink("anywhere", "/directory_that_does_not_exist")`
     */
    interface DoesNotExist : CreateSymbolicLinkError, EelFsError.DoesNotExist

    /**
     * Examples:
     * * `createSymbolicLink("anywhere", "/etc/passwd")`
     * * `createSymbolicLink("anywhere", "/home")`
     */
    interface FileAlreadyExists : CreateSymbolicLinkError, EelFsError.AlreadyExists

    /**
     * Example: `createSymbolicLink("anywhere", "/etc/passwd/oops")`
     */
    interface NotDirectory : CreateSymbolicLinkError, EelFsError.NotDirectory

    /**
     * Example:
     * * With non-root permissions: `createSymbolicLink("anywhere", "/root/oops")`
     */
    interface PermissionDenied : CreateSymbolicLinkError, EelFsError.PermissionDenied

    /**
     * Everything else, including `ELOOP`.
     * Despite an allegedly related name, the errno `ELOOP` has nothing to do with symlinks creation,
     * and it can appear only in this case:
     * ```
     * createSymbolicLink("/tmp/foobar", "/tmp/foobar") // OK
     * createSymbolicLink("anywhere", "/tmp/foobar/oops") // Other("something about ELOOP")
     * ```
     */
    interface Other : CreateSymbolicLinkError, EelFsError.Other
  }
}

@ApiStatus.Internal
interface LocalEelFileSystemWindowsApi : EelFileSystemWindowsApi, LocalEelFileSystemApi

/**
 * Windows-specific surface of [EelFileSystemApi] (Windows file info and operations).
 */
@ApiStatus.Internal
interface EelFileSystemWindowsApi : EelFileSystemApi {
  override val user: EelUserWindowsInfo

  /**
   * Returns the roots of the fixed drives, for example `C:\`.
   * The list does not include network, removable, or optical drives: the IDE does not support a project on them,
   * and access to them can be slow.
   */
  suspend fun getRootDirectories(): Collection<EelPath>

  @CheckReturnValue
  suspend fun createDirectory(path: EelPath): EelResult<Unit, EelFileSystemApi.CreateDirectoryError>

  @Deprecated("Use the method with the builder")
  @CheckReturnValue
  override suspend fun listDirectoryWithAttrs(
    path: EelPath,
    symlinkPolicy: EelFileSystemApi.SymlinkPolicy,
  ): EelResult<
    Collection<Pair<String, EelWindowsFileInfo>>,
    EelFileSystemApi.ListDirectoryError>

  @CheckReturnValue
  override suspend fun listDirectoryWithAttrs(@GeneratedBuilder args: EelFileSystemApi.ListDirectoryWithAttrsArgs): EelResult<
    Collection<Pair<String, EelWindowsFileInfo>>,
    EelFileSystemApi.ListDirectoryError> =
    listDirectoryWithAttrs(path = args.path, symlinkPolicy = args.symlinkPolicy)

  @Deprecated("Use the method with the builder")
  @CheckReturnValue
  override suspend fun stat(path: EelPath, symlinkPolicy: EelFileSystemApi.SymlinkPolicy): EelResult<
    EelWindowsFileInfo,
    StatError>

  @CheckReturnValue
  override suspend fun stat(@GeneratedBuilder args: EelFileSystemApi.StatArgs): EelResult<EelWindowsFileInfo, StatError> =
    stat(path = args.path, symlinkPolicy = args.symlinkPolicy)

  @CheckReturnValue
  suspend fun createSymbolicLink(target: SymbolicLinkTarget, linkPath: EelPath): EelResult<Unit, CreateSymbolicLinkError>
}

@CheckReturnValue
@Deprecated("Use the method with the builder")
@ApiStatus.Internal
suspend fun EelFileSystemApi.changeAttributes(
  path: EelPath,
  setup: (EelFileSystemApi.ChangeAttributesOptions.Builder).() -> Unit,
): EelResult<Unit, EelFileSystemApi.ChangeAttributesError> {
  val options = EelFileSystemApi.ChangeAttributesOptions.Builder().apply(setup).build()
  return changeAttributes(path, options)
}

@CheckReturnValue
@Deprecated("Use the method with the builder")
@ApiStatus.Internal
suspend fun EelFileSystemApi.openForWriting(path: EelPath, setup: (EelFileSystemApi.WriteOptions.Builder).() -> Unit): EelResult<EelOpenedFile.Writer, EelFileSystemApi.FileWriterError> {
  val options = EelFileSystemApi.WriteOptions.Builder(path).apply(setup).build()
  return openForWriting(options)
}

@CheckReturnValue
@Deprecated("Use the method with the builder")
@ApiStatus.Internal
suspend fun EelFileSystemApi.copy(
  source: EelPath,
  target: EelPath,
  setup: (EelFileSystemApi.CopyOptions.Builder).() -> Unit,
): EelResult<Unit, EelFileSystemApi.CopyError> {
  val options = EelFileSystemApi.CopyOptions.Builder(source, target).apply(setup).build()
  return copy(options)
}

@CheckReturnValue
@Deprecated("Use the method with the builder")
@ApiStatus.Internal
suspend fun EelFileSystemApi.createTemporaryDirectory(setup: (EelFileSystemApi.CreateTemporaryEntryOptions.Builder).() -> Unit): EelResult<EelPath, EelFileSystemApi.CreateTemporaryEntryError> {
  val options = EelFileSystemApi.CreateTemporaryEntryOptions.Builder().apply(setup).build()
  return createTemporaryDirectory(options)
}
