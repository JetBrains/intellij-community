// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.wm.ex.ProjectFrameCapability
import com.intellij.openapi.wm.impl.headertoolbar.ProjectToolbarWidgetPresentable
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.SystemIndependent

/**
 * Names the recent projects whose directory is internal to the product. It is the twin of
 * [ProjectFrameCapability.SUPPRESS_OWN_LOCATION] for a project that is not open: a recent project has a path and no project.
 *
 * The user did not choose such a directory. So the row of the project in each list of [RecentProjectListActionProvider]
 * shows the given name and no path, see [ProjectToolbarWidgetPresentable.projectPathToDisplay]. The project also takes no
 * part in the search for the projects of one name: no path can tell its row from another row.
 */
@ApiStatus.Internal
interface RecentProjectOwnLocationSuppressor {
  /**
   * Returns the name to show for each project of [paths] whose directory the UI must not show. A path with no entry keeps
   * the row of the platform.
   *
   * [paths] are the paths of the local recent projects of one list. The platform calls this once for each list that it
   * builds, on any thread.
   */
  fun namesOfProjectsWithNoLocation(paths: Collection<@SystemIndependent String>): Map<@SystemIndependent String, @NlsSafe String>

  companion object {
    @JvmField
    val EP_NAME: ExtensionPointName<RecentProjectOwnLocationSuppressor> = ExtensionPointName("com.intellij.recentProjectOwnLocationSuppressor")
  }
}
