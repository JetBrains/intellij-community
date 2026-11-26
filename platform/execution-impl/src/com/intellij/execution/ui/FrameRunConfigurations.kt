// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.ui

import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesService
import com.intellij.openapi.wm.ex.ProjectFrameCapability
import com.intellij.openapi.wm.impl.IdeFrameGuests
import org.jetbrains.annotations.ApiStatus

/**
 * The run configurations of a frame that shows several projects, see [IdeFrameGuests].
 *
 * The run projects of a frame are the projects whose run configurations the Run widget shows: the frame owner and its frame
 * guests. A frame owner with [ProjectFrameCapability.SUPPRESS_OWN_RUN_CONFIGURATIONS] is not a run project.
 */
@ApiStatus.Internal
object FrameRunConfigurations {
  /**
   * The run projects of the frame that shows [project], in the order to list them in the UI, see [IdeFrameGuests.orderedProjectsOf].
   * A frame guest that is not initialized, because it still opens or closes, is not in the list.
   */
  @JvmStatic
  fun runProjectsOf(project: Project): List<Project> {
    val frameOwner = IdeFrameGuests.frameOwnerOf(project)
    val suppressesOwner = service<ProjectFrameCapabilitiesService>().has(frameOwner, ProjectFrameCapability.SUPPRESS_OWN_RUN_CONFIGURATIONS)
    return IdeFrameGuests.orderedProjectsOf(frameOwner).filter {
      if (it === frameOwner) !suppressesOwner else !it.isDisposed && it.isInitialized
    }
  }
}
