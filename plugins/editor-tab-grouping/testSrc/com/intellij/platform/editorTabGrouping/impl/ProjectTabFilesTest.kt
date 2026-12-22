// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.editorTabGrouping.impl

import com.intellij.ide.scratch.ScratchFileService
import com.intellij.ide.scratch.RootType
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.workspace.workspace
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.nio.file.Path

/** Project groups over real files. */
@TestApplication
@Timeout(30)
class ProjectTabFilesTest {
  private val rootFixture = tempPathFixture()
  private val outsideFixture = tempPathFixture()
  private val projectFixture = projectFixture()
  private val moduleFixture = projectFixture.moduleFixture(rootFixture, addPathToSourceRoot = true)

  @Test
  fun `moves and ancestor renames change the owner and unrelated events change nothing`(): Unit = timeoutRunBlocking {
    val project = moduleFixture.get().project
    val root = directory(rootFixture.get())
    val outside = directory(outsideFixture.get())
    val (parent, file) = edtWriteAction {
      val parent = root.createChildDirectory(this@ProjectTabFilesTest, "parent")
      parent to parent.createChildData(this@ProjectTabFilesTest, "File.kt")
    }
    val tab = TabFile(file, project)
    val resolver = TestGroupResolver()
    var publications = 0
    val controller = TabGroupingController(this, resolver) { publications++ }
    withContext(Dispatchers.EDT) {
      controller.frameChanged(FrameRootLookup.of(listOf(FrameRoot(rootFixture.get(), project))))
      controller.refresh(listOf(tab), true, groupByProject = true)
    }
    controller.awaitResolution()
    withContext(Dispatchers.EDT) { assertEquals(project.name, controller.group(tab)?.name) }
    val resolved = resolver.resolvedTabCount
    val published = publications

    edtWriteAction {
      repeat(100) { index ->
        val other = outside.createChildData(this@ProjectTabFilesTest, "other$index")
        other.rename(this@ProjectTabFilesTest, "renamed$index")
        other.delete(this@ProjectTabFilesTest)
      }
    }
    controller.awaitResolution()
    assertEquals(resolved, resolver.resolvedTabCount)
    assertEquals(published, publications)

    edtWriteAction { parent.move(this@ProjectTabFilesTest, outside) }
    waitUntil { withContext(Dispatchers.EDT) { controller.isResolved(tab) && controller.group(tab) == null } }
    edtWriteAction { parent.rename(this@ProjectTabFilesTest, "renamed") }
    edtWriteAction { parent.move(this@ProjectTabFilesTest, root) }
    waitUntil { withContext(Dispatchers.EDT) { controller.group(tab) != null } }
    edtWriteAction { file.delete(this@ProjectTabFilesTest) }
    waitUntil { withContext(Dispatchers.EDT) { controller.group(tab) == null } }
  }

  @Test
  fun `a plain project owns the files of its content roots`(): Unit = timeoutRunBlocking {
    val project = moduleFixture.get().project
    val lookup = frameRootLookups(project.workspace).first { it.find(rootFixture.get()) != null }
    val owner = lookup.find(rootFixture.get().resolve("src/File.kt")) as FrameRootMatch.Owner
    assertEquals(project, owner.project)
    assertNull(lookup.find(outsideFixture.get()))
    val scratches = Path.of(ScratchFileService.getInstance().getRootPath(RootType.getAllRootTypes().first()))
    assertEquals(FrameRootMatch.Excluded, lookup.find(scratches.resolve("scratch.txt")))
  }

  @Test
  fun `the index finds the tabs below a changed path and forgets closed tabs`() {
    val index = ObservedPathIndex()
    index.observe("first", setOf("/a/src/File.kt"))
    index.observe("second", setOf("/a/src/Other.kt", "/b/File.kt"))
    assertEquals(setOf("first", "second"), index.keysOf(listOf("/a/src")))
    assertEquals(setOf("second"), index.keysOf(listOf("/b", "/unknown")))
    assertFalse(index.isObserved("/a/sr"))
    index.observe("second", setOf("/c/File.kt"))
    assertFalse(index.isObserved("/b"))
    assertTrue(index.isObserved("/c"))
    index.remove("first")
    index.remove("second")
    assertEquals(0, index.size)
  }

  private suspend fun directory(path: Path): VirtualFile = withContext(Dispatchers.IO) {
    checkNotNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(path))
  }
}
