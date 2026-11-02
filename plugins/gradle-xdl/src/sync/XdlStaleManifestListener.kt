// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl.sync

import com.intellij.gradle.xdl.XdlFileTypes
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.AsyncFileListener
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.ui.EditorNotifications
import java.nio.file.Path

/**
 * Marks a build's manifest stale when one of its snapshotted inputs changes.
 *
 * The toolkit documents exactly two edits that stale a manifest:
 *  - a structural change to `settings.gradle.xdl` (`pluginManagement`, `plugins`, `include`), and
 *  - a change to a plugin's `<plugin-id>.xdl` descriptor, whose defaults are snapshotted at sync time.
 *
 * Schema sources are deliberately *not* watched: universe selectors are live globs re-matched at read time, so
 * adding or editing an `.xdls` takes effect immediately and does not even change a universe's content address.
 *
 * Since this plugin has no parser, a value-only settings edit is indistinguishable from a structural one and
 * will also flag. That over-triggers in the safe direction, because a re-sync is idempotent. By default the
 * sync then runs automatically after a quiet period; with auto-sync off, the notification offers it instead.
 */
internal class XdlStaleManifestListener(private val project: Project) : AsyncFileListener {

  override fun prepareChange(events: List<VFileEvent>): AsyncFileListener.ChangeApplier? {
    val touched = LinkedHashSet<Path>()
    for (event in events) {
      val buildRoot = buildRootOf(event) ?: continue
      touched.add(buildRoot)
    }
    if (touched.isEmpty()) return null

    return object : AsyncFileListener.ChangeApplier {
      override fun afterVfsChange() {
        if (project.isDisposed) return
        val syncService = XdlSyncService.getInstance(project)
        touched.forEach(syncService::inputsChanged)
        EditorNotifications.getInstance(project).updateAllNotifications()
      }
    }
  }

  /**
   * The build root an event stales, or `null` when the event does not touch a snapshotted input.
   *
   * A create event carries no [VirtualFile] yet, so it is resolved from its parent and child name.
   */
  private fun buildRootOf(event: VFileEvent): Path? {
    if (event is VFileCreateEvent) {
      if (event.isDirectory) return null
      if (!isSnapshottedInput(event.childName, event.parent)) return null
      return XdlBuildLayout.findBuildRoot(event.parent)
    }

    val file = event.file ?: return null
    if (file.isDirectory) return null
    val parent = file.parent ?: return null
    if (!isSnapshottedInput(file.name, parent)) return null
    return XdlBuildLayout.findBuildRoot(file)
  }

  /**
   * Mirrors [XdlFileTypes.isSettingsScript] and [XdlFileTypes.isPluginDescriptor], but works from a name plus
   * parent directory so it can also classify a file that does not exist yet.
   */
  private fun isSnapshottedInput(name: String, parent: VirtualFile): Boolean {
    if (name.equals(XdlFileTypes.SETTINGS_SCRIPT_NAME, ignoreCase = true)) return true
    val isConfig = name.endsWith(".$CONFIG_EXTENSION", ignoreCase = true)
    val isGradleScript = name.endsWith(".gradle.$CONFIG_EXTENSION", ignoreCase = true)
    // A plugin descriptor is `<plugin-id>.xdl` directly under `src/main/xdl`.
    return isConfig && !isGradleScript && parent.name == "xdl"
  }

  private companion object {
    const val CONFIG_EXTENSION = "xdl"
  }
}
