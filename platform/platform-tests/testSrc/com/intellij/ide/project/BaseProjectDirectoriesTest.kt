// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.project

import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.project.BaseProjectDirectories
import com.intellij.openapi.project.BaseProjectDirectories.Companion.getBaseDirectories
import com.intellij.openapi.project.BaseProjectDirectoriesDiff
import com.intellij.openapi.project.BaseProjectDirectoriesListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.toVirtualFileUrl
import com.intellij.platform.workspace.jps.entities.ExcludeUrlEntity
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualDirectory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

@TestApplication
class BaseProjectDirectoriesTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)

  @Test
  fun `add remove content root`() {
    val module = projectFixture.get().createModule()
    val listener = Listener(module)

    val root1 = projectDirFixture.get().newVirtualDirectory("root1")
    val root2 = projectDirFixture.get().newVirtualDirectory("root2")
    checkBaseDirectories()

    ModuleRootModificationUtil.addContentRoot(module, root1)
    checkBaseDirectories(root1)
    listener.checkDiff(setOf(), setOf(root1))

    ModuleRootModificationUtil.addContentRoot(module, root2)
    checkBaseDirectories(root1, root2)
    listener.checkDiff(setOf(), setOf(root2))

    PsiTestUtil.removeContentEntry(module, root1)
    checkBaseDirectories(root2)
    listener.checkDiff(setOf(root1), setOf())

    PsiTestUtil.removeContentEntry(module, root2)
    listener.checkDiff(setOf(root2), setOf())

    checkBaseDirectories()
  }

  @Test
  fun `add inner content root`() {
    val module = projectFixture.get().createModule()
    val listener = Listener(module)

    val root = projectDirFixture.get().newVirtualDirectory("root")
    ModuleRootModificationUtil.addContentRoot(module, root)

    checkBaseDirectories(root)
    listener.checkDiff(setOf(), setOf(root))

    val inner = projectDirFixture.get().newVirtualDirectory("root/inner")
    ModuleRootModificationUtil.addContentRoot(module, inner)
    checkBaseDirectories(root)
    listener.assertNoEventsAfterLastChecking()
  }

  @Test
  fun `add remove outer content root`() {
    val module = projectFixture.get().createModule()
    val listener = Listener(module)

    val outer = projectDirFixture.get().newVirtualDirectory("root")
    val inner = projectDirFixture.get().newVirtualDirectory("root/inner")
    ModuleRootModificationUtil.addContentRoot(module, inner)
    checkBaseDirectories(inner)
    listener.checkDiff(setOf(), setOf(inner))

    ModuleRootModificationUtil.addContentRoot(module, outer)
    checkBaseDirectories(outer)
    listener.checkDiff(setOf(inner), setOf(outer))

    PsiTestUtil.removeContentEntry(module, outer)
    checkBaseDirectories(inner)
    listener.checkDiff(setOf(outer), setOf(inner))
  }

  @Test
  fun `moving a content root into a subdirectory re-roots even if another entity references the old url`() {
    val module = projectFixture.get().createModule()
    val outer = projectDirFixture.get().newVirtualDirectory("root")
    val inner = projectDirFixture.get().newVirtualDirectory("root/inner")

    ModuleRootModificationUtil.addContentRoot(module, outer)
    checkBaseDirectories(outer)

    // An unrelated entity keeps referencing `outer`'s URL (models e.g. a Radler ProjectModelEntity,
    // which outlives content-root changes). It must NOT pin `outer` as a base directory once no
    // root-contributing entity points at it.
    addStandaloneExcludeUrl(outer)
    checkBaseDirectories(outer)

    // "Change Project Root" from the opened folder down to a nested one: add the inner content root
    // and drop the outer one.
    ModuleRootModificationUtil.addContentRoot(module, inner)
    PsiTestUtil.removeContentEntry(module, outer)

    // `outer` must be evicted so the view re-roots to `inner`. Regression: it used to stay because
    // the eviction check only asked "does any entity reference this URL?" — which the unrelated
    // entity above answers `true`, wrongly shadowing the nested `inner` root.
    checkBaseDirectories(inner)
  }

  @Test
  fun `find content root for a file`() {
    val module = projectFixture.get().createModule()
    val root = projectDirFixture.get().newVirtualDirectory("root")
    ModuleRootModificationUtil.addContentRoot(module, root)
    checkBaseDirectories(root)

    val dir = VfsTestUtil.createDir(root, "dir")
    val fileInDir = VfsTestUtil.createFile(dir, "file.txt")

    val service = BaseProjectDirectories.getInstance(projectFixture.get())
    assertSame(root, service.getBaseDirectoryFor(root))
    assertSame(root, service.getBaseDirectoryFor(dir))
    assertSame(root, service.getBaseDirectoryFor(fileInDir))

    val externalDir = projectDirFixture.get().newVirtualDirectory("extDir")
    val externalFile = VfsTestUtil.createFile(externalDir, "file.txt")
    assertNull(service.getBaseDirectoryFor(externalDir))
    assertNull(service.getBaseDirectoryFor(externalFile))
  }

  @Test
  fun `guess project directory doesn't return an invalid base directory`() {
    val module = projectFixture.get().createModule()
    val root = projectDirFixture.get().newVirtualDirectory("root")
    ModuleRootModificationUtil.addContentRoot(module, root)
    checkBaseDirectories(root)

    VfsTestUtil.deleteFile(root)

    val guessedDirectory = projectFixture.get().guessProjectDir()
    assertTrue(guessedDirectory == null || guessedDirectory.isValid,
               "A guessed project directory must be safe to use after a content root is invalidated")
  }

  @Test
  fun `add duplicate content roots and remove one`() {
    val module1 = projectFixture.get().createModule(name = "module1")
    val module2 = projectFixture.get().createModule(name = "module2")

    val root = projectDirFixture.get().newVirtualDirectory("root")
    checkBaseDirectories()

    ModuleRootModificationUtil.addContentRoot(module1, root)
    checkBaseDirectories(root)

    ModuleRootModificationUtil.addContentRoot(module2, root)
    checkBaseDirectories(root)

    PsiTestUtil.removeContentEntry(module2, root)
    checkBaseDirectories(root)

    PsiTestUtil.removeContentEntry(module1, root)
    checkBaseDirectories()
  }

  @Test
  fun `rename content root`() {
    val module = projectFixture.get().createModule()
    val listener = Listener(module)
    val root = projectDirFixture.get().newVirtualDirectory("root")
    ModuleRootModificationUtil.addContentRoot(module, root)
    checkBaseDirectories(root)
    listener.checkDiff(setOf(), setOf(root))

    renameDirectory(root, "root_56")
    checkBaseDirectories(root)
    listener.assertNoEventsAfterLastChecking()

    PsiTestUtil.removeContentEntry(module, root)
    checkBaseDirectories()
    listener.checkDiff(setOf(root), setOf())
  }

  @Test
  fun `rename parent directory of content root`() {
    val module = projectFixture.get().createModule()
    val parent = projectDirFixture.get().newVirtualDirectory("parent")
    val root = projectDirFixture.get().newVirtualDirectory("parent/root")
    ModuleRootModificationUtil.addContentRoot(module, root)
    checkBaseDirectories(root)

    renameDirectory(parent, "parent_56")
    checkBaseDirectories(root)

    PsiTestUtil.removeContentEntry(module, root)
    checkBaseDirectories()
  }

  @Test
  fun `move content root`() {
    val module = projectFixture.get().createModule()
    val root = projectDirFixture.get().newVirtualDirectory("source/root")
    val target = projectDirFixture.get().newVirtualDirectory("target")
    ModuleRootModificationUtil.addContentRoot(module, root)
    checkBaseDirectories(root)

    moveDirectory(root, target)
    checkBaseDirectories(root)

    PsiTestUtil.removeContentEntry(module, root)
    checkBaseDirectories()
  }

  @Test
  fun `move content root into another content root`() {
    val module1 = projectFixture.get().createModule(name = "module1")
    val module2 = projectFixture.get().createModule(name = "module2")
    val root1 = projectDirFixture.get().newVirtualDirectory("root1")
    val root2 = projectDirFixture.get().newVirtualDirectory("root2")
    ModuleRootModificationUtil.addContentRoot(module1, root1)
    ModuleRootModificationUtil.addContentRoot(module2, root2)
    checkBaseDirectories(root1, root2)

    moveDirectory(root2, root1)
    checkBaseDirectories(root1)
  }

  @Test
  fun `rename content root after another content root is deleted`() {
    val module = projectFixture.get().createModule()
    val root1 = projectDirFixture.get().newVirtualDirectory("root1")
    val root2 = projectDirFixture.get().newVirtualDirectory("root2")
    ModuleRootModificationUtil.addContentRoot(module, root1)
    ModuleRootModificationUtil.addContentRoot(module, root2)
    checkBaseDirectories(root1, root2)

    VfsTestUtil.deleteFile(root1)
    renameDirectory(root2, "root2_56")
    waitUntilChangesAreApplied(projectFixture.get())

    assertTrue(root2 in projectFixture.get().getBaseDirectories())
  }

  @Test
  fun `remove content root and delete its directory in one write action`() {
    val module = projectFixture.get().createModule()
    val root = projectDirFixture.get().newVirtualDirectory("root")
    ModuleRootModificationUtil.addContentRoot(module, root)
    checkBaseDirectories(root)

    WriteAction.runAndWait<IOException> {
      ModuleRootModificationUtil.updateModel(module) { model ->
        model.removeContentEntry(model.contentEntries.single { it.file == root })
      }
      root.delete(this)
    }
    checkBaseDirectories()
  }

  private fun renameDirectory(dir: VirtualFile, newName: String) {
    WriteAction.runAndWait<IOException> { dir.rename(this, newName) }
  }

  private fun moveDirectory(dir: VirtualFile, newParent: VirtualFile) {
    WriteAction.runAndWait<IOException> { dir.move(this, newParent) }
  }

  private fun checkBaseDirectories(vararg files: VirtualFile) {
    waitUntilChangesAreApplied(projectFixture.get())

    assertEquals(files.toSet(), projectFixture.get().getBaseDirectories())
  }

  private fun addStandaloneExcludeUrl(dir: VirtualFile) {
    timeoutRunBlocking {
      val workspaceModel = WorkspaceModel.getInstance(projectFixture.get())
      val url = dir.toVirtualFileUrl(workspaceModel.getVirtualFileUrlManager())
      workspaceModel.update("test: add standalone ExcludeUrlEntity") { storage ->
        storage.addEntity(ExcludeUrlEntity(url, TestEntitySource))
      }
    }
  }

  private object TestEntitySource : EntitySource

  private class Listener(module: com.intellij.openapi.module.Module) {

    private val project = module.project
    private val diffs = mutableListOf<BaseProjectDirectoriesDiff>()
    private var lastCheckDiffsCounter = 0

    init {
      BaseProjectDirectories.getInstance(project)
      project.messageBus.connect(module).subscribe(BaseProjectDirectories.TOPIC, object : BaseProjectDirectoriesListener {
        override fun changed(project: Project, diff: BaseProjectDirectoriesDiff) {
          diffs.add(diff)
        }
      })
    }

    fun checkDiff(removed: Set<VirtualFile>, added: Set<VirtualFile>) {
      waitUntilChangesAreApplied(project)

      assert(diffs.isNotEmpty()) { "No diff changes captured" }
      lastCheckDiffsCounter = diffs.size

      val lastDiff = diffs.last()
      assertEquals(removed.toSet(), lastDiff.removed)
      assertEquals(added.toSet(), lastDiff.added)
    }

    fun assertNoEventsAfterLastChecking() {
      assert(diffs.size == lastCheckDiffsCounter) { "Diff event(s) was fired but was not expected" }
    }
  }
}

private fun waitUntilChangesAreApplied(project: Project) {
  Thread.sleep(30)
  while (BaseProjectDirectories.getInstance(project).isProcessing) {
    Thread.sleep(10)
  }
}
