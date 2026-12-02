// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.options.newEditor

import com.intellij.openapi.components.service
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurableGroup
import com.intellij.openapi.project.Project
import com.intellij.util.concurrency.annotations.RequiresEdt
import org.jetbrains.annotations.ApiStatus

/**
 * A Settings window that shows a loading panel until the configurable tree is ready.
 */
@ApiStatus.Internal
interface SettingsLoadingWindow {
  /** Returns `true` when the window is closed. */
  @get:RequiresEdt
  val isClosed: Boolean

  /**
   * Replaces the loading panel with the Settings tree of [groups]. It does nothing after the user closed the window.
   */
  @RequiresEdt
  fun showContent(groups: List<ConfigurableGroup>, configurable: Configurable?, filter: String?)

  @RequiresEdt
  fun close()
}

/**
 * Application service factory for [SettingsNonModalDialog].
 *
 * Override this service (with `overrides="true"`) to provide a custom subclass of
 * [SettingsNonModalDialog] — e.g. to fire remote-dev RD events on settings lifecycle hooks.
 *
 * @see SettingsDialogFactory for the modal-settings equivalent
 */
// extended externally
@ApiStatus.Internal
open class SettingsNonModalDialogFactory {
  companion object {
    @JvmStatic
    fun getInstance(): SettingsNonModalDialogFactory = service()
  }

  /**
   * Shows the single settings window of [project].
   *
   * [groups] is called only when a window must be created, so a repeat open of an already open
   * window builds no configurable tree. [configurable] receives the groups that the window shows,
   * because the tree selects a node by the [Configurable] instance.
   */
  open fun show(
    project: Project,
    groups: () -> List<ConfigurableGroup>,
    configurable: (List<ConfigurableGroup>) -> Configurable?,
    filter: String?,
  ) {
    SettingsNonModalDialog.getOrCreate(project, groups, configurable, filter, ::createDialog).show()
  }

  /**
   * `true` when [showLoading] can open the window before the configurable tree exists.
   * A factory with its own window class gets `false`, and its window opens after the tree build.
   */
  open val isLoadingWindowSupported: Boolean
    get() = javaClass == SettingsNonModalDialogFactory::class.java

  /**
   * Shows the Settings window of [project] with a loading panel. Returns `null` when a Settings window is open.
   */
  @RequiresEdt
  open fun showLoading(project: Project): SettingsLoadingWindow? {
    if (!isLoadingWindowSupported) return null
    return SettingsNonModalDialog.showLoading(project)
  }

  @ApiStatus.OverrideOnly
  protected open fun createDialog(
    project: Project,
    groups: List<ConfigurableGroup>,
    configurable: Configurable?,
    filter: String?,
  ): SettingsNonModalDialog = SettingsNonModalDialog(project, groups, configurable, filter)
}
