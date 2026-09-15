// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl.sync

import com.intellij.gradle.xdl.settings.XdlSettings
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.externalSystem.service.project.manage.ProjectDataImportListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import java.nio.file.Path

/**
 * Refreshes the XDL schema manifest after a successful Gradle sync.
 *
 * This is the whole point of integrating with Gradle sync rather than leaving `xdl-gradle-sync` to the user:
 * IDEA's sync already knows the linked build roots and already ran Gradle, so the moment it finishes is exactly
 * when a structural change to `settings.gradle.xdl` — a new plugin, a new included build, a new subproject —
 * has landed and the manifest needs rewriting.
 *
 * Sync runs after import rather than inside it: the XDL pass is a separate, light Tooling API invocation, and
 * blocking IDEA's import on it would make every sync slower for no benefit.
 */
internal class XdlGradleImportListener(private val project: Project) : ProjectDataImportListener {

  override fun onImportFinished(projectPath: String?) {
    if (!XdlSettings.getInstance(project).syncOnGradleImport) return
    if (!Registry.`is`("gradle.xdl.sync.on.gradle.import", true)) return

    val buildRoot = resolveXdlBuildRoot(projectPath) ?: return
    LOG.debug { "Gradle import finished for $projectPath; refreshing XDL schemas at $buildRoot" }
    XdlSyncService.getInstance(project).scheduleSync(buildRoot, XdlSyncReason.GRADLE_IMPORT)
  }

  /**
   * The imported path is the linked Gradle build root. Accept it only when it actually holds a settings script
   * Gradle would route — a plain Groovy/Kotlin build has no XDL manifest to maintain.
   */
  private fun resolveXdlBuildRoot(projectPath: String?): Path? {
    val candidate = projectPath?.let { runCatching { Path.of(it) }.getOrNull() }
                    ?: XdlBuildLayout.findBuildRoot(project)
                    ?: return null
    return candidate.takeIf { XdlBuildLayout.isXdlBuild(it) }
  }

  companion object {
    private val LOG = Logger.getInstance(XdlGradleImportListener::class.java)
  }
}
