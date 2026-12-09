// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.roots.impl

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.platform.backend.workspace.WorkspaceEntityLifecycleSupporter
import com.intellij.platform.workspace.jps.entities.ProjectStoreDirectoryEntity
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.useProjectAsync
import com.intellij.workspaceModel.ide.impl.WorkspaceEntityLifecycleSupporterUtils
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectory
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.seconds

@TestApplication
internal class ProjectStoreWatchRootsTest {
  @Test
  fun `watch the project store outside content roots`(@TempDir projectDir: Path): Unit = timeoutRunBlocking(timeout = 30.seconds) {
    val storePath = projectDir.resolve(Project.DIRECTORY_STORE_FOLDER).createDirectory()
    val project = checkNotNull(ProjectManagerEx.getInstanceEx().openProjectAsync(projectDir, OpenProjectTask { createModule = false }))
    project.useProjectAsync {
      val store = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(storePath))
      val rootManager = ProjectRootManager.getInstance(project) as ProjectRootManagerComponent
      readAction { assertFalse(store.path in rootManager.watchedRootPaths.first) }

      val supporter = WorkspaceEntityLifecycleSupporter.EP_NAME.extensionList.single {
        it.getEntityClass() == ProjectStoreDirectoryEntity::class.java
      }
      WorkspaceEntityLifecycleSupporterUtils.ensureEntitiesInWorkspaceAreAsProviderDefined(project, supporter)

      readAction {
        assertFalse(ProjectFileIndex.getInstance(project).isInContent(store))
        assertTrue(store.path in rootManager.watchedRootPaths.first)
      }
    }
  }

  @Test
  fun `watch the project and workspace files`(@TempDir projectDir: Path): Unit = timeoutRunBlocking(timeout = 30.seconds) {
    val projectFile = projectDir.resolve("test.ipr")
    projectFile.writeText("""<project version="4"/>""")
    val project = checkNotNull(ProjectManagerEx.getInstanceEx().openProjectAsync(projectFile, OpenProjectTask { createModule = false }))
    project.useProjectAsync {
      val rootManager = ProjectRootManager.getInstance(project) as ProjectRootManagerComponent
      readAction {
        val (recursivePaths, _) = rootManager.watchedRootPaths
        assertTrue(projectFile.invariantSeparatorsPathString in recursivePaths)
        assertTrue(projectDir.resolve("test.iws").invariantSeparatorsPathString in recursivePaths)
      }
    }
  }
}
