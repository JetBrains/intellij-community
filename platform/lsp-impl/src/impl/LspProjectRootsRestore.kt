// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.impl

import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.project.BaseProjectDirectories
import com.intellij.openapi.project.BaseProjectDirectories.Companion.getBaseDirectories
import com.intellij.openapi.project.BaseProjectDirectoriesDiff
import com.intellij.openapi.project.BaseProjectDirectoriesListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.impl.ProjectRootPersistentStateComponent
import com.intellij.openapi.util.io.NioFiles
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.toNioPathOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration

/**
 * Waits up to [timeout] until every saved root of [project] that exists on disk is within one of its base directories, see
 * [BaseProjectDirectories]. The project open registers the saved roots (`ProjectRootsSynchronizer`), but the editors of a reopened
 * project can be restored before that. Returns true at once when no saved root exists on disk, and false on timeout.
 */
internal suspend fun awaitProjectRootsRestored(project: Project, timeout: Duration): Boolean {
  if (!Registry.`is`("ide.create.project.root.entity", true)) return true
  val urls = project.serviceAsync<ProjectRootPersistentStateComponent>().projectRootUrls
  val savedRoots = withContext(Dispatchers.IO) { existingDirectories(urls) }
  if (savedRoots.isEmpty()) return true
  val changes = Channel<Unit>(Channel.CONFLATED)
  val connection = project.messageBus.connect()
  try {
    connection.subscribe(BaseProjectDirectories.TOPIC, object : BaseProjectDirectoriesListener {
      override fun changed(project: Project, diff: BaseProjectDirectoriesDiff) {
        changes.trySend(Unit)
      }
    })
    return withTimeoutOrNull(timeout) {
      while (!areCovered(savedRoots, baseDirectoryPaths(project))) changes.receive()
    } != null
  }
  finally {
    connection.disconnect()
  }
}

private fun baseDirectoryPaths(project: Project): List<Path> = project.getBaseDirectories().mapNotNull { it.toNioPathOrNull() }

private fun existingDirectories(urls: List<String>): List<Path> = urls.mapNotNull { url ->
  if (!url.startsWith(StandardFileSystems.FILE_PROTOCOL_PREFIX)) return@mapNotNull null
  NioFiles.toPath(VfsUtilCore.urlToPath(url))?.takeIf { Files.isDirectory(it) }
}

/** The base directories keep only the topmost roots, so a saved root nested in another root is never a base directory itself. */
private fun areCovered(saved: Collection<Path>, covering: Collection<Path>): Boolean =
  saved.all { root -> covering.any { root.startsWith(it) } }
