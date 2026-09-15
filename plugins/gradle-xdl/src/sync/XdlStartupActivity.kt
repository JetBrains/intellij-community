// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl.sync

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.vfs.VirtualFileManager

/**
 * Registers the staleness listener for a project that contains an XDL build.
 *
 * `AsyncFileListener` is an application-level concern, so it is attached programmatically with the project's
 * own lifetime rather than through an extension point.
 */
internal class XdlStartupActivity : ProjectActivity {
  override suspend fun execute(project: Project) {
    if (project.isDefault) return
    if (XdlBuildLayout.findBuildRoot(project) == null) return
    project.service<XdlProjectListenerRegistrar>().register(project)
  }
}

@Service(Service.Level.PROJECT)
internal class XdlProjectListenerRegistrar : Disposable {
  @Volatile
  private var registered = false

  fun register(project: Project) {
    if (registered) return
    registered = true
    VirtualFileManager.getInstance().addAsyncFileListener(XdlStaleManifestListener(project), this)
  }

  override fun dispose() = Unit
}
