// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.logger
import com.intellij.platform.containerEngine.eel.ContainerEelDescriptor
import com.intellij.platform.eel.EelMachine
import com.intellij.platform.eel.nioFs.impl.EelMachineNioFsUriProvider
import com.intellij.platform.eel.nioFs.impl.MultiRoutingFileSystemBackend
import com.intellij.platform.eel.provider.getResolvedEelMachine
import com.intellij.platform.ijent.community.impl.ijentFailSafeFileSystemApi
import com.intellij.platform.ijent.community.impl.nio.IjentNioFileSystemProvider
import com.intellij.platform.ijent.community.impl.nio.fs.IjentEphemeralRootAwareFileSystemProvider
import com.intellij.platform.util.annotations.paths.NioPath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.job
import java.net.URI
import java.nio.file.FileStore
import java.nio.file.FileSystem
import java.nio.file.FileSystemAlreadyExistsException
import java.util.concurrent.ConcurrentHashMap

/**
 * The extension `com.intellij.multiRoutingFileSystemBackend` for the roots of [ContainerEelRoots].
 *
 * [compute] parses the root of a path without I/O. The first real file operation on the file system deploys IJent
 * through [com.intellij.platform.eel.provider.toEelApi] of the descriptor, see [ijentFailSafeFileSystemApi].
 * A path that is not a served root gives null: a local path, a Docker path with the empty or an endpoint selector, and a Dev Container path.
 * So this backend and the backend of the Docker plugin never claim the same path.
 *
 * Unlike the Docker plugin, the file system does not read the bind mounts of the container from the local file system.
 * Each operation goes through IJent.
 *
 * [scope] is the scope of the extension. It runs the deployments of [ijentFailSafeFileSystemApi], and its end closes the file systems.
 */
internal class ContainerEelMrfsBackend(private val scope: CoroutineScope) : MultiRoutingFileSystemBackend {
  private class Record(val descriptor: ContainerEelDescriptor, val fileSystem: FileSystem)

  /** The key is the root path of the descriptor. */
  private val records = ConcurrentHashMap<String, Record>()

  override fun compute(localFS: FileSystem, sanitizedPath: String): FileSystem? {
    if (!hasContainerPrefix(sanitizedPath)) return null
    return try {
      val descriptor = ContainerEelRoots.descriptorOfPath(sanitizedPath) ?: return null
      records.computeIfAbsent(descriptor.rootPathString) { Record(descriptor, createFileSystem(localFS, descriptor)) }.fileSystem
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      LOG.error("Cannot create the file system of $sanitizedPath", e)
      null
    }
  }

  /**
   * The same check as [ContainerEelRoots.hasContainerPrefix]. It is a member with string literals, so a local path loads no class,
   * not even [ContainerEelRoots].
   */
  private fun hasContainerPrefix(sanitizedPath: String): Boolean =
    sanitizedPath.startsWith("/\$docker.ij/") || sanitizedPath.startsWith("/\$podman.ij/") ||
    sanitizedPath.startsWith("//docker.ij/") || sanitizedPath.startsWith("//podman.ij/")

  private fun createFileSystem(localFS: FileSystem, descriptor: ContainerEelDescriptor): FileSystem {
    // The local file system builds the root. `Path.of` would route the root back into this backend.
    val localRoot = localFS.getPath(descriptor.rootPathString)
    val uri = ContainerEelRoots.nioFsUri(descriptor)
    val ijentFsProvider = IjentNioFileSystemProvider.getInstance()
    try {
      val ijentFs = ijentFailSafeFileSystemApi(scope, descriptor, checkIsIjentInitialized = null)
      val fileSystem = ijentFsProvider.newFileSystem(uri, IjentNioFileSystemProvider.newFileSystemMap(ijentFs))
      scope.coroutineContext.job.invokeOnCompletion {
        fileSystem.close()
      }
    }
    catch (_: FileSystemAlreadyExistsException) {
      // Another backend instance registered the file system before. It is the same container.
    }
    return IjentEphemeralRootAwareFileSystemProvider(
      root = localRoot,
      ijentFsProvider = ijentFsProvider,
      originalFsProvider = localFS.provider(),
      // A listing of the root directories must not deploy IJent.
      useRootDirectoriesFromOriginalFs = false,
      eelDescriptor = descriptor,
    ).getFileSystem(uri)
  }

  /** The roots that [compute] served before. The function does no I/O. */
  override fun getCustomRoots(): Collection<@NioPath String> = records.keys.toList()

  /** The file stores of the served roots whose machine has a running session. The function deploys no IJent. */
  override fun getCustomFileStores(localFS: FileSystem): Collection<FileStore> =
    records.values
      .filter { it.descriptor.getResolvedEelMachine()?.isConnected == true }
      .flatMap { it.fileSystem.fileStores }

  private companion object {
    private val LOG = logger<ContainerEelMrfsBackend>()
  }
}

/** The extension `com.intellij.eelMachineNioFsUriProvider`: the URI of [ContainerEelRoots.nioFsUri] for a [ContainerEelMachine]. */
internal class ContainerEelMachineNioFsUriProvider : EelMachineNioFsUriProvider {
  override fun getNioFsUri(machine: EelMachine): URI? =
    when (machine) {
      is ContainerEelMachine -> ContainerEelRoots.nioFsUri(machine.descriptor)
      else -> null
    }
}
