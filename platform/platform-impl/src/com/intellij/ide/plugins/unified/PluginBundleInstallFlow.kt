// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins.unified

import com.intellij.ide.IdeBundle
import com.intellij.ide.plugins.PluginBundleDescriptor
import com.intellij.ide.plugins.PluginBundleDescriptorFile
import com.intellij.ide.plugins.PluginBundleInstallPlanner
import com.intellij.ide.plugins.PluginBundleInstallPreview
import com.intellij.ide.plugins.PluginBundleInstallSelection
import com.intellij.ide.plugins.PluginBundleRegistry
import com.intellij.ide.plugins.PluginBundleRepository
import com.intellij.ide.plugins.PluginBundleRepositoryEntry
import com.intellij.ide.plugins.PluginBundleUpdateSources
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.ide.plugins.RepositoryBundleInstallSources
import com.intellij.openapi.components.service
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.Nls
import javax.swing.JComponent

// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
/**
 * The plan and the review of one bundle install. [prepare] makes it, and [plan] gives the plan of the user. The
 * Plugins page and [StandalonePluginBundleInstall] use it.
 *
 * @property file the descriptor file of the repository record, or `null` for a bundle with only an installed record
 * @property repositoryUrl the repository of the bundle, or `null` for the Marketplace and for an unknown source
 * @property preview the preview of the install, see [PluginBundleInstallPlanner.preview]
 */
internal class PluginBundleInstallFlow private constructor(
  private val planner: PluginBundleInstallPlanner,
  val file: PluginBundleDescriptorFile?,
  val repositoryUrl: String?,
  val preview: PluginBundleInstallPreview,
  private val defaultPlan: PluginBundleInstallSelection,
) {
  /**
   * Returns the plan of the install, or `null` when the user cancels the review dialog. The dialog opens only when the
   * bundle source cannot supply the default plan.
   *
   * [preview] is the [PluginBundleInstallPreview.Ready] value of [PluginBundleInstallFlow.preview]. [parent] is the
   * parent component of the dialog, [name] is the name of the bundle in its title, and [scope] runs the dependency
   * resolution of the dialog.
   */
  @RequiresEdt
  suspend fun plan(
    preview: PluginBundleInstallPreview.Ready,
    parent: JComponent,
    name: String,
    scope: CoroutineScope,
  ): PluginBundleInstallSelection? {
    if (preview.canInstallFromBundleSource(repositoryUrl, defaultPlan)) return defaultPlan

    suspend fun resolve(selection: Map<PluginId, String?>): PluginBundleInstallSelection =
      withContext(Dispatchers.IO) { coroutineToIndicator { planner.resolveSelection(preview, selection) } }

    val dialog = PluginBundleInstallDialog(parent, name, repositoryUrl, preview, defaultPlan, scope, ::resolve)
    dialog.show()
    return dialog.confirmedPlan
  }

  /**
   * Returns the ready preview of the install, or `null` when the bundle gives no install. [showError] gets the message
   * of each rejection that the user must see.
   *
   * An installed record gives no message. Only the Plugins page can get it, and the page shows Uninstall for such a
   * bundle. The suggestion mode plans an installed bundle, so it never gets one.
   */
  suspend fun readyPreview(showError: suspend (@Nls String) -> Unit): PluginBundleInstallPreview.Ready? =
    when (val preview = preview) {
      is PluginBundleInstallPreview.AlreadyInstalled -> null
      PluginBundleInstallPreview.IncompatibleBuild -> {
        showError(IdeBundle.message("plugin.bundles.install.incompatible"))
        null
      }
      is PluginBundleInstallPreview.Ready -> preview
    }

  companion object {
    /**
     * Loads the descriptor of the bundle and plans its install. [repositoryEntry] gives the descriptor file and the
     * repository of the bundle. [installed] gives the descriptor of a bundle without a repository record, and then the
     * update source of the bundle gives the repository. [suggestion] goes to [PluginBundleInstallPlanner.preview].
     *
     * The bundle needs [repositoryEntry] or [installed].
     */
    suspend fun prepare(
      registry: PluginBundleRegistry,
      repositoryEntry: PluginBundleRepositoryEntry?,
      installed: PluginBundleDescriptor? = null,
      suggestion: Boolean = false,
    ): PluginBundleInstallFlow = withContext(Dispatchers.IO) {
      coroutineToIndicator { indicator ->
        val file = repositoryEntry?.let { PluginBundleRepository.loadDescriptorFile(it, indicator) }
        val descriptor = file?.descriptor
                         ?: checkNotNull(installed) { "The bundle has no repository record and no installed record" }
        val repositoryUrl = repositoryEntry?.repositoryUrl ?: service<PluginBundleUpdateSources>()[descriptor.id]?.repositoryUrl
        val build = PluginManagerCore.buildNumber
        val planner = PluginBundleInstallPlanner(registry, PluginManagerCore.getPluginSet(), build, repositoryUrl,
                                                 RepositoryBundleInstallSources(build, indicator))
        val preview = planner.preview(descriptor, includeRecommended = false, suggestion = suggestion)
        val defaultPlan = when (preview) {
          is PluginBundleInstallPreview.Ready -> planner.resolveSelection(preview, preview.defaultSelection)
          is PluginBundleInstallPreview.AlreadyInstalled, PluginBundleInstallPreview.IncompatibleBuild ->
            PluginBundleInstallSelection(emptyList(), emptyList(), emptyList())
        }
        PluginBundleInstallFlow(planner, file, repositoryUrl, preview, defaultPlan)
      }
    }
  }
}
