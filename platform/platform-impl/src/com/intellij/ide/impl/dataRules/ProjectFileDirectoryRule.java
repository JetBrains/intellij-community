// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.impl.dataRules;

import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataMap;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesKt;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

final class ProjectFileDirectoryRule {
  static @Nullable VirtualFile getData(@NotNull DataMap dataProvider) {
    Project project = dataProvider.get(CommonDataKeys.PROJECT);
    if (project == null) {
      return null;
    }
    // the own directory of a project with ProjectFrameCapability.SUPPRESS_OWN_LOCATION is no location for the user, another one stays
    return ProjectFrameCapabilitiesKt.isOwnLocationSuppressed(project)
           ? ProjectFrameCapabilitiesKt.guessProjectDirForUser(project)
           : project.getBaseDir();
  }
}