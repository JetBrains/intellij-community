// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework.junit5.fixture

import com.intellij.openapi.project.Project
import com.intellij.openapi.workspace.Workspace
import com.intellij.openapi.workspace.impl.WorkspaceFactory
import org.jetbrains.annotations.TestOnly
import java.nio.file.Path

/** Gives a [TwoProjectTestWorkspace] for a project under [hostDirectory]. */
@TestOnly
internal class TwoProjectTestWorkspaceFactory(private val hostDirectory: Path) : WorkspaceFactory {
  override fun createWorkspace(project: Project, identityFile: Path): Workspace? {
    return if (identityFile.startsWith(hostDirectory)) TwoProjectTestWorkspace(project) else null
  }
}
