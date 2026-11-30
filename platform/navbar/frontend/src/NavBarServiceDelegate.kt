// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.navbar.frontend

import com.intellij.openapi.actionSystem.DataContext
import com.intellij.platform.navbar.NavBarVmItem
import kotlinx.coroutines.flow.Flow

/**
 * The navigation bar data of one project. It builds no UI. [WorkspaceNavBarService] builds the bars of the workspace from it.
 *
 * An implementation is a project service. Its constructor attaches it with [WorkspaceNavBarService.attach] in the scope of the service,
 * so [WorkspaceNavBarService] gets [activityFlow] until the project closes.
 */
interface NavBarServiceDelegate {

  /**
   * Fires on a change of the data of the project that can change the items of a bar, such as a file status or a problem.
   * [WorkspaceNavBarService] fires on the UI activity and on the editor events itself.
   */
  fun activityFlow(): Flow<Unit>

  suspend fun defaultModel(): NavBarVmItem

  suspend fun contextModel(ctx: DataContext): List<NavBarVmItem>

  /** Navigates to [item] in the project of this delegate. */
  suspend fun navigate(item: NavBarVmItem)
}
