// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.externalSystem.service.internal;

import com.intellij.openapi.externalSystem.model.ExternalSystemException;
import com.intellij.openapi.externalSystem.model.DataNode;
import com.intellij.openapi.externalSystem.model.project.ProjectData;
import org.jetbrains.annotations.ApiStatus.Internal;
import org.jetbrains.annotations.Nullable;

/**
 * Marker exception that signals a failed resolve.
 * It carries partial project data to import when the resolve produced any.
 *
 * @see ExternalSystemResolveProjectTask#doExecute
 */
@Internal
public class ExternalSystemPartialResolutionException extends ExternalSystemException {

  private final @Nullable DataNode<ProjectData> myPartialProjectData;

  public ExternalSystemPartialResolutionException(@Nullable DataNode<ProjectData> partialProjectData) {
    myPartialProjectData = partialProjectData;
  }

  public @Nullable DataNode<ProjectData> getPartialProjectData() {
    return myPartialProjectData;
  }
}
