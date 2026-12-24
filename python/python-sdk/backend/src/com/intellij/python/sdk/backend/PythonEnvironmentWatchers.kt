// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.sdk.backend

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.AsyncFileListener
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VFileProperty
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent
import com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The watchers of the paths of the Python environments of the application, see [PythonEnvironmentKey]: one file
 * listener for each environment, for every project that watches it. A change of the children of a directory of the
 * `sys.path` of an environment, such as a package that is installed there, runs the runnable of each project that
 * watches it, such as a request for an update of its interpreter. A directory of the environment that a tool deletes or
 * creates again does the same, so the interpreter shows the version of the new environment. The updates of one
 * environment merge into one, see [PythonEnvironments].
 *
 * The paths are the `sys.path` of the last update of the environment, see [PythonEnvironments.factsIfReady]. An
 * environment that no update read yet has no paths, and its first update gives them.
 */
@Service(Service.Level.APP)
@ApiStatus.Internal
class PythonEnvironmentWatchers {
  private class Environment(val listener: Disposable) {
    val watches = CopyOnWriteArrayList<Runnable>()
  }

  private val environments = ConcurrentHashMap<PythonEnvironmentKey, Environment>()

  /**
   * Runs [onChange] on a pooled thread on each change under the paths of the environment [key], while [parent] lives. A
   * [parent] that is already disposed watches nothing.
   */
  fun watch(key: PythonEnvironmentKey, parent: Disposable, onChange: Runnable) {
    synchronized(environments) {
      if (!Disposer.tryRegister(parent) { unwatch(key, onChange) }) return
      environments.computeIfAbsent(key) { Environment(listen(it)) }.watches += onChange
    }
  }

  private fun unwatch(key: PythonEnvironmentKey, onChange: Runnable) {
    synchronized(environments) {
      val environment = environments[key] ?: return
      environment.watches -= onChange
      if (environment.watches.isEmpty()) {
        environments.remove(key)
        Disposer.dispose(environment.listener)
      }
    }
  }

  private fun listen(key: PythonEnvironmentKey): Disposable {
    val listener = Disposer.newDisposable("The paths of the Python environment $key")
    VirtualFileManager.getInstance().addAsyncFileListener(object : AsyncFileListener {
      override fun prepareChange(events: List<VFileEvent>): AsyncFileListener.ChangeApplier? {
        val sysPath = sysPathOf(key)
        if (sysPath.isEmpty()) return null
        val roots = rootsOf(sysPath)
        if (events.any { it.changesChildrenOf(roots) || it.replacesParentOf(sysPath) }) {
          environments[key]?.watches?.forEach { ApplicationManager.getApplication().executeOnPooledThread(it) }
        }
        else {
          // The refresh reports the change under the root itself, and that event runs the watches.
          val linked = rootsChangedThroughLink(events, roots)
          if (linked.isNotEmpty()) VfsUtil.markDirtyAndRefresh(true, true, true, *linked.toTypedArray())
        }
        // No continuation in a write action is needed.
        return null
      }
    }, listener)
    return listener
  }

  /** The `sys.path` of [key] with `/` separators, as the last update read it. Its directories can be gone. */
  private fun sysPathOf(key: PythonEnvironmentKey): List<String> =
    PythonEnvironments.getInstance().factsIfReady(key)?.sysPath.orEmpty().map(FileUtil::toSystemIndependentName)

  /** The directories of [sysPath] that are there. */
  private fun rootsOf(sysPath: List<String>): Set<VirtualFile> =
    sysPath.mapNotNullTo(HashSet()) { path ->
      try {
        LocalFileSystem.getInstance().findFileByNioFile(Path.of(path))
      }
      catch (_: InvalidPathException) {
        null
      }
    }

  /** The number of the file listeners, one for each watched environment. */
  @TestOnly
  fun listenerCountForTests(): Int = environments.size

  companion object {
    @JvmStatic
    fun getInstance(): PythonEnvironmentWatchers = service()
  }
}

/** Whether this event changes the children of one of [roots]. */
private fun VFileEvent.changesChildrenOf(roots: Set<VirtualFile>): Boolean {
  val parent = parentOfChangedChild() ?: return false
  return parent in roots
}

/**
 * Whether this event creates or deletes a directory that holds one of [sysPath], or the path itself. A tool that builds
 * the environment again on another Python makes such events: the new environment has other library directories, so no
 * event comes for the children of the old ones.
 *
 * A checkout can make very many events, so the event of a file ends before its path is computed.
 */
private fun VFileEvent.replacesParentOf(sysPath: List<String>): Boolean {
  val isDirectory = when (this) {
    is VFileCreateEvent -> isDirectory
    is VFileDeleteEvent -> file.isDirectory
    else -> false
  }
  return isDirectory && sysPath.any { FileUtil.startsWith(it, path) }
}

/**
 * The directory whose children this event changes, or `null`. A change of the content or of a property changes no
 * children.
 */
private fun VFileEvent.parentOfChangedChild(): VirtualFile? {
  if (this is VFileContentChangeEvent || this is VFilePropertyChangeEvent) return null
  // A create event has no file yet, only its parent.
  return if (this is VFileCreateEvent) parent else file?.parent
}

/**
 * The roots of [roots] whose children [events] change through a symlink: the parent of the changed child is another path
 * of the root. The file watcher of WSL can report a change with a path through a link, such as `lib64 -> lib` of a Linux
 * virtual environment. The VFS then refreshes only that path, and the root stays stale.
 */
private fun rootsChangedThroughLink(events: List<VFileEvent>, roots: Set<VirtualFile>): List<VirtualFile> {
  val rootNames = roots.mapTo(HashSet()) { it.name }
  // A root can be under a link itself, such as `/var -> /private/var` on macOS, so both sides compare without links.
  val rootsByCanonical by lazy { roots.associateBy { it.canonicalFile ?: it } }
  return events.mapNotNull { event ->
    val parent = event.parentOfChangedChild() ?: return@mapNotNull null
    // A path through a link to a directory keeps the name of the root, unless the link is the parent itself. So any
    // other event costs one lookup, and only these resolve their links.
    if (parent.name !in rootNames && !parent.`is`(VFileProperty.SYMLINK)) return@mapNotNull null
    rootsByCanonical[parent.canonicalFile ?: return@mapNotNull null]?.takeIf { it != parent }
  }.distinct()
}
