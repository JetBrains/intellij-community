// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:ApiStatus.Internal

package com.intellij.openapi.workspace.impl

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.workspace.LegacyWorkspaceHostApi
import com.intellij.openapi.workspace.Workspace
import org.jetbrains.annotations.ApiStatus

/**
 * The key of [project] in a state of this workspace. A state element with no key belongs to the host project.
 *
 * Gives `null` for the host project, and the system-independent `basePath` for each other member.
 */
@ApiStatus.Internal
@OptIn(LegacyWorkspaceHostApi::class)
fun Workspace.memberKey(project: Project): String? {
  return if (project === hostProject) null else project.basePath?.let(FileUtil::toSystemIndependentName)
}
