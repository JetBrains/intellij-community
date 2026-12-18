// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.core.fileIndex

import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.AdditionalLibraryRootsProvider
import com.intellij.openapi.roots.SyntheticLibrary
import com.intellij.openapi.roots.impl.DirectoryIndexExcludePolicy
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.refreshAndFindVirtualDirectory
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualDirectory
import com.intellij.workspaceModel.core.fileIndex.impl.TraverseState
import com.intellij.workspaceModel.core.fileIndex.impl.WorkspaceFileIndexEx
import com.intellij.workspaceModel.core.fileIndex.impl.WorkspaceFileSets
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

@TestApplication
internal class NonIncrementalContributorsUrlTest {
  private val libraryDirFixture = vfsDeletedTempPathFixture()
  private val libraryDir: Path get() = libraryDirFixture.get()

  private val projectDirFixture = testFixture {
    val directory = vfsDeletedTempPathFixture().init()
    val libraryDir = libraryDirFixture.init()
    edtWriteAction {
      for (path in listOf("library/src", "library/bin", "library/excluded", "excluded")) {
        directory.newVirtualDirectory(path)
      }
      libraryDir.newVirtualDirectory("src")
    }
    initialized(directory) {}
  }
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)
  private val disposableFixture = disposableFixture()

  @Test
  fun `traversal refreshes synthetic library roots before URL lookup`(): Unit = timeoutRunBlocking {
    edtWriteAction {
      val root = checkNotNull(libraryDir.refreshAndFindVirtualDirectory()).findChild("src")!!
      val library = SyntheticLibrary.newImmutableLibrary(listOf(root))
      val provider = object : AdditionalLibraryRootsProvider() {
        override fun getAdditionalProjectLibraries(project: Project): Collection<SyntheticLibrary> = listOf(library)
      }
      AdditionalLibraryRootsProvider.EP_NAME.point.registerExtension(provider, disposableFixture.get())
      WorkspaceFileIndexEx.getInstance(projectFixture.get()).indexData.resetCustomContributors()
      assertUrlsAbsent(listOf(root))

      val state = TraverseState.getTraverseState(root, projectFixture.get())
      assertNotNull(state)
      assertTrue(state!!.isIndexable)
      assertUrlRegistered(root)
    }
  }

  @Test
  fun `synthetic library roots have registered URLs`(): Unit = timeoutRunBlocking {
    val roots = edtWriteAction {
      val sourceRoot = checkNotNull(projectDirFixture.get().refreshAndFindVirtualDirectory()).findFileByRelativePath("library/src")!!
      val binaryRoot = checkNotNull(projectDirFixture.get().refreshAndFindVirtualDirectory()).findFileByRelativePath("library/bin")!!
      val excludedRoot = checkNotNull(projectDirFixture.get().refreshAndFindVirtualDirectory()).findFileByRelativePath("library/excluded")!!
      val roots = listOf(sourceRoot, binaryRoot, excludedRoot)
      assertUrlsAbsent(roots)
      val library = SyntheticLibrary.newImmutableLibrary(listOf(sourceRoot), listOf(binaryRoot), setOf(excludedRoot), null)
      val provider = object : AdditionalLibraryRootsProvider() {
        override fun getAdditionalProjectLibraries(project: Project): Collection<SyntheticLibrary> = listOf(library)
      }
      AdditionalLibraryRootsProvider.EP_NAME.point.registerExtension(provider, disposableFixture.get())
      WorkspaceFileIndexEx.getInstance(projectFixture.get()).indexData.resetCustomContributors()
      roots
    }
    readAction {
      for (root in roots) {
        assertUrlRegistered(root)
      }
    }
  }

  @Test
  fun `existing roots from an exclude policy have registered URLs`(): Unit = timeoutRunBlocking {
    val root = edtWriteAction {
      val root = checkNotNull(projectDirFixture.get().refreshAndFindVirtualDirectory()).findFileByRelativePath("excluded")!!
      assertUrlsAbsent(listOf(root))
      val policy = object : DirectoryIndexExcludePolicy {
        override fun getExcludeUrlsForProject(): Array<String> = arrayOf(root.url)
      }
      DirectoryIndexExcludePolicy.EP_NAME.getPoint(projectFixture.get()).registerExtension(policy, disposableFixture.get())
      WorkspaceFileIndexEx.getInstance(projectFixture.get()).indexData.resetCustomContributors()
      root
    }
    readAction {
      assertUrlRegistered(root)
    }
  }

  private fun assertUrlsAbsent(roots: List<VirtualFile>) {
    val urlManager = projectFixture.get().workspaceModel.getVirtualFileUrlManager()
    roots.forEach { assertNull(urlManager.get(it.url), "The URL must be absent before registration: ${it.url}") }
  }

  private fun assertUrlRegistered(root: VirtualFile) {
    val index = WorkspaceFileIndexEx.getInstance(projectFixture.get())
    val fileSets = index.indexData.getFileSetsAt(root)
    assertNotEquals(WorkspaceFileSets.EMPTY, fileSets)
    val url = projectFixture.get().workspaceModel.getVirtualFileUrlManager().get(root.url)
    assertNotNull(url, "The file sets have no registered URL: ${root.url}")
    assertEquals(fileSets, index.getFileSetsAt(url!!))
  }
}
