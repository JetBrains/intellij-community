// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.eel.provider.utils

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.project.Project
import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EnvironmentVariablesOptionsBuilder
import com.intellij.platform.eel.isPosix
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.eel.provider.toEelApiBlocking
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import java.nio.file.Path

@ApiStatus.Experimental
object EelSystemFolderUtils {
  @JvmStatic
  suspend fun getCommonDataFolder(descriptor: EelDescriptor): Path {
    if (descriptor === LocalEelDescriptor) return PathManager.getCommonDataPath()

    return getCommonDataFolder(descriptor.toEelApiBlocking())
  }

  @JvmStatic
  suspend fun getCommonDataFolder(eel: EelApi): Path {
    if (eel.descriptor === LocalEelDescriptor) return PathManager.getCommonDataPath()

    // Compose the path in the host's own form: `getDefaultCommonDataPathFor` may return a raw environment value
    // (XDG_DATA_HOME, APPDATA), which is a host-native string that `Path.of` would misroute to the local file system.
    val optionsBuilder = EnvironmentVariablesOptionsBuilder()
    if (eel.platform.isPosix) {
      optionsBuilder.loginInteractiveViaShell()
    }
    val options = optionsBuilder.build()
    val envs = withContext(Dispatchers.IO) { eel.exec.environmentVariables(options).await() }
    val remotePath = PathManager.getDefaultCommonDataPathFor(
      eel.platform.toOs(),
      eel.userInfo.home.toString(),
      envs,
    )
    return EelPath.parse(remotePath, eel.descriptor).asNioPath()
  }

  /**
   * Returns the default settings directory that an IDE with the path selector of this process uses on the machine of [eel].
   * An IDE that started with a custom config path writes elsewhere.
   */
  @JvmStatic
  suspend fun getConfigFolder(eel: EelApi): Path {
    if (eel.descriptor === LocalEelDescriptor) return PathManager.getOriginalConfigDir()

    val selector = PathManager.getPathsSelector() ?: "IJ-Platform"
    // Compose the path in the host's own form: `getDefaultCommonDataPathFor` may return a raw environment value
    // (XDG_DATA_HOME, APPDATA), which is a host-native string that `Path.of` would misroute to the local file system.
    val optionsBuilder = EnvironmentVariablesOptionsBuilder().apply {
      if (eel.platform.isPosix) {
        loginInteractiveViaShell()
      }
    }
    val options = optionsBuilder.build()
    val envs = withContext(Dispatchers.IO) { eel.exec.environmentVariables(options).await() }
    val configPath = PathManager.getDefaultConfigPathFor(
      eel.platform.toOs(),
      eel.userInfo.home.toString(),
      selector,
      envs,
    )
    return EelPath.parse(configPath, eel.descriptor).asNioPath()
  }

  @JvmStatic
  @RequiresBackgroundThread(generateAssertion = false)
  fun getSystemFolder(project: Project): Path = getSystemFolder(project.getEelDescriptor().toEelApiBlocking())

  @JvmStatic
  @RequiresBackgroundThread(generateAssertion = false)
  fun getSystemFolder(descriptor: EelDescriptor): Path = getSystemFolder(descriptor.toEelApiBlocking())

  @JvmStatic
  @RequiresBackgroundThread(generateAssertion = false)
  fun getSystemFolder(eel: EelApi): Path {
    if (eel.descriptor === LocalEelDescriptor) return PathManager.getSystemDir()

    val selector = PathManager.getPathsSelector() ?: "IJ-Platform"
    val systemPath = PathManager.getDefaultSystemPathFor(
      eel.platform.toOs(),
      eel.userInfo.home.toString(),
      selector,
      eel.exec.fetchLoginShellEnvVariablesBlocking()
    )
    return EelPath.parse(systemPath, eel.descriptor).asNioPath()
  }

  /**
   * Creates an [EelPathUtils.TransferTarget] that stages transferred content under
   * `<systemFolder>/[relativeDirectory]/<source.fileName>` on [descriptor].
   * When [descriptor] is [LocalEelDescriptor], the resolver returns the source path, so no transfer happens.
   *
   * The staged copy is re-synchronized on every call. Pass `resyncOnEachCall = false` for content that never changes,
   * to reuse the copy staged by an earlier call and to skip the per-call content walk.
   */
  @JvmStatic
  @JvmOverloads
  fun createTransferTarget(
    descriptor: EelDescriptor,
    relativeDirectory: Path,
    resyncOnEachCall: Boolean = EelPathUtils.TransferTarget.DEFAULT_RESYNC_ON_EACH_CALL,
  ): EelPathUtils.TransferTarget {
    require(!relativeDirectory.isAbsolute) { "relativeDirectory must be relative: $relativeDirectory" }
    return EelPathUtils.TransferTarget.Explicit(descriptor, resyncOnEachCall) { source: Path ->
      if (descriptor === LocalEelDescriptor) {
        // Staging into the local system folder would only copy content that is already on this machine.
        return@Explicit source
      }
      val fileName = source.fileName?.toString() ?: error("Source path must have a file or directory name: $source")
      var targetDir = getSystemFolder(descriptor)
      for (part in relativeDirectory) {
        val partName = part.toString()
        if (partName.isNotEmpty()) {
          targetDir = targetDir.resolve(partName)
        }
      }
      targetDir.resolve(fileName)
    }
  }
}
