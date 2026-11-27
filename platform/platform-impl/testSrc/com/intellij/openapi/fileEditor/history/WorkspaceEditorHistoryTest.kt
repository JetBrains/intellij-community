// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.history

import com.intellij.ide.ui.UISettings
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileSystem
import com.intellij.openapi.vfs.ex.temp.TempFileSystem
import com.intellij.openapi.vfs.impl.VirtualFilePointerManagerImpl
import com.intellij.openapi.vfs.pointers.VirtualFilePointerManager
import com.intellij.openapi.workspace.workspace
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Files

@TestApplication
internal class WorkspaceEditorHistoryTest {
  private val projectAFixture = projectFixture()
  private val projectBFixture = projectFixture()
  private val pathFixture = tempPathFixture()

  private val projectA: Project
    get() = projectAFixture.get()

  private val projectB: Project
    get() = projectBFixture.get()

  private val history: WorkspaceEditorHistory
    get() = projectA.workspace.service<WorkspaceEditorHistory>()

  @Test
  fun `the order interleaves the events of two projects`() {
    val (a1, b1, a2) = files("a1", "b1", "a2")
    history.moveToTop(projectA, a1)
    history.moveToTop(projectB, b1)
    history.moveToTop(projectA, a2)
    history.moveToTop(projectB, b1)

    assertThat(history.entries()).containsExactly(
      WorkspaceEditorHistory.Entry(projectA, a1),
      WorkspaceEditorHistory.Entry(projectA, a2),
      WorkspaceEditorHistory.Entry(projectB, b1),
    )
    assertThat(history.fileList(projectA)).containsExactly(a1, a2)
    assertThat(history.hasBeenOpen(projectB, b1)).isTrue()
    assertThat(history.hasBeenOpen(projectA, b1)).isFalse()
  }

  @Test
  fun `the order registers the project of the workspace with no call of the project history`() {
    val (x, y) = files("x", "y")
    history.loadState(WorkspaceEditorHistory.State(listOf(
      WorkspaceEditorHistory.Item(project = null, url = x.url),
      WorkspaceEditorHistory.Item(project = keyOfB(), url = y.url),
    )))

    // project B is not in the workspace of project A, so its record waits for a registration
    assertThat(history.entries()).containsExactly(WorkspaceEditorHistory.Entry(projectA, x))
  }

  @Test
  fun `a saved record keeps its position at the join and a new file goes to the oldest end`() {
    val (x, y, z, w) = files("x", "y", "z", "w")
    history.loadState(WorkspaceEditorHistory.State(listOf(
      WorkspaceEditorHistory.Item(project = null, url = x.url),
      WorkspaceEditorHistory.Item(project = keyOfB(), url = y.url),
      WorkspaceEditorHistory.Item(project = null, url = z.url),
    )))

    history.register(projectA, listOf(x, z))
    history.register(projectB, listOf(w, y))

    assertThat(history.entries().map { it.file }).containsExactly(w, x, y, z)
    assertThat(history.fileList(projectB)).containsExactly(w, y)

    history.register(projectB, listOf(w, y))
    assertThat(history.entries().map { it.file }).containsExactly(w, x, y, z)
  }

  @Test
  fun `the trim drops the oldest records of any project`() {
    val (a1, b1, a2, b2) = files("a1", "b1", "a2", "b2")
    val settings = UISettings.getInstance()
    val limit = settings.recentFilesLimit
    try {
      settings.recentFilesLimit = 1
      history.moveToTop(projectA, a1)
      history.moveToTop(projectB, b1)
      history.moveToTop(projectA, a2)
      history.moveToTop(projectB, b2)

      assertThat(history.entries().map { it.file }).containsExactly(a2, b2)
    }
    finally {
      settings.recentFilesLimit = limit
    }
  }

  @Test
  fun `a member that joins a full order gets no record of its files`() {
    val (a1, a2, b1) = files("a1", "a2", "b1")
    val settings = UISettings.getInstance()
    val limit = settings.recentFilesLimit
    try {
      settings.recentFilesLimit = 1
      history.register(projectA, emptyList())
      history.moveToTop(projectA, a1)
      history.moveToTop(projectA, a2)

      history.register(projectB, listOf(b1))

      assertThat(history.entries().map { it.file }).containsExactly(a1, a2)
      assertThat(history.fileList(projectB)).isEmpty()
    }
    finally {
      settings.recentFilesLimit = limit
    }
  }

  @Test
  fun `a member that joins again does not bring back a file that the order dropped`() {
    val (a1, a2, b1, b2) = files("a1", "a2", "b1", "b2")
    val settings = UISettings.getInstance()
    val limit = settings.recentFilesLimit
    try {
      settings.recentFilesLimit = 1
      history.register(projectA, emptyList())
      history.register(projectB, emptyList())
      history.moveToTop(projectA, a1)
      history.moveToTop(projectA, a2)
      history.moveToTop(projectB, b1)
      history.moveToTop(projectB, b2)

      history.loadState(history.getState())
      history.register(projectA, listOf(a1, a2))
      history.register(projectB, listOf(b1, b2))

      assertThat(history.entries().map { it.file }).containsExactly(b1, b2)
      assertThat(history.fileList(projectA)).isEmpty()
    }
    finally {
      settings.recentFilesLimit = limit
    }
  }

  @Test
  fun `a saved record stays when the member has no local entry`() {
    val (b1) = files("b1")
    history.loadState(WorkspaceEditorHistory.State(listOf(WorkspaceEditorHistory.Item(project = keyOfB(), url = b1.url))))

    history.register(projectB, emptyList())

    assertThat(history.fileList(projectB)).containsExactly(b1)
  }

  @Test
  fun `a member that leaves keeps its records in the saved state`() {
    val (a1, b1, a2) = files("a1", "b1", "a2")
    history.register(projectA, emptyList())
    history.register(projectB, emptyList())
    history.moveToTop(projectA, a1)
    history.moveToTop(projectB, b1)
    history.moveToTop(projectA, a2)

    history.unregister(projectB)

    assertThat(history.fileList(projectB)).isEmpty()
    val state = history.getState()
    assertThat(state.entries).containsExactly(
      WorkspaceEditorHistory.Item(project = null, url = a1.url),
      WorkspaceEditorHistory.Item(project = keyOfB(), url = b1.url),
      WorkspaceEditorHistory.Item(project = null, url = a2.url),
    )

    history.loadState(state)
    history.register(projectA, listOf(a1, a2))
    history.register(projectB, listOf(b1))

    assertThat(history.entries()).containsExactly(
      WorkspaceEditorHistory.Entry(projectA, a1),
      WorkspaceEditorHistory.Entry(projectB, b1),
      WorkspaceEditorHistory.Entry(projectA, a2),
    )
  }

  @Test
  fun `a member that leaves drops the records of its light files`() {
    val (b1) = files("b1")
    val pointers = VirtualFilePointerManager.getInstance() as VirtualFilePointerManagerImpl
    val identities = pointers.numberOfCachedUrlToIdentity()
    history.register(projectB, emptyList())
    history.moveToTop(projectB, LightVirtualFile("left-light.txt"))
    history.moveToTop(projectB, b1)
    assertThat(pointers.numberOfCachedUrlToIdentity()).isEqualTo(identities + 1)

    history.unregister(projectB)

    assertThat(pointers.numberOfCachedUrlToIdentity()).isEqualTo(identities)
    assertThat(history.getState().entries).containsExactly(WorkspaceEditorHistory.Item(project = keyOfB(), url = b1.url))
  }

  @Test
  fun `a file that is deleted and created again keeps its record`() {
    val (a1) = files("a1")
    history.register(projectA, emptyList())
    history.moveToTop(projectA, a1)

    val parent = a1.parent
    WriteAction.runAndWait<Throwable> { a1.delete(this) }
    assertThat(history.fileList(projectA)).isEmpty()

    val created = WriteAction.computeAndWait<VirtualFile, Throwable> { parent.createChildData(this, a1.name) }
    assertThat(history.fileList(projectA)).containsExactly(created)
    assertThat(history.hasBeenOpen(projectA, created)).isTrue()

    history.moveToTop(projectA, created)
    assertThat(history.getState().entries).containsExactly(WorkspaceEditorHistory.Item(project = null, url = created.url))
  }

  @Test
  fun `a light file stays in the order`() {
    val opened = LightVirtualFile("light.txt")
    val joined = LightVirtualFile("joined.txt")

    history.register(projectA, listOf(joined))
    history.moveToTop(projectA, opened)

    assertThat(history.fileList(projectA)).containsExactly(joined, opened)
    assertThat(history.hasBeenOpen(projectA, opened)).isTrue()

    history.remove(projectA, joined)
    assertThat(history.fileList(projectA)).containsExactly(opened)
  }

  @Test
  fun `the saved state holds no light file and no file that must not persist`() {
    val (a1) = files("a1")
    history.register(projectA, emptyList())
    history.moveToTop(projectA, LightVirtualFile("light.txt"))
    history.moveToTop(projectA, NotPersistedFile("temporary.txt"))
    history.moveToTop(projectA, a1)

    assertThat(history.getState().entries).containsExactly(WorkspaceEditorHistory.Item(project = null, url = a1.url))
  }

  @Test
  fun `the load skips a URL with no file system`() {
    val (a1) = files("a1")

    history.loadState(WorkspaceEditorHistory.State(listOf(
      WorkspaceEditorHistory.Item(project = null, url = LightVirtualFile("light.txt").url),
      WorkspaceEditorHistory.Item(project = null, url = a1.url),
    )))
    history.register(projectA, listOf(a1))

    assertThat(history.fileList(projectA)).containsExactly(a1)
    assertThat(history.getState().entries).containsExactly(WorkspaceEditorHistory.Item(project = null, url = a1.url))
  }

  /** A file of a registered file system that the editor history takes and does not save. */
  private class NotPersistedFile(name: String) : LightVirtualFile(name), EditorHistoryManager.IncludeInEditorHistoryFile {
    override fun getFileSystem(): VirtualFileSystem = TempFileSystem.getInstance()

    override fun isPersistedInEditorHistory(): Boolean = false
  }

  private fun keyOfB(): String = FileUtil.toSystemIndependentName(projectB.basePath!!)

  private fun files(vararg names: String): List<VirtualFile> {
    return names.map { name ->
      val path = Files.writeString(pathFixture.get().resolve("$name.txt"), name)
      LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!
    }
  }
}
