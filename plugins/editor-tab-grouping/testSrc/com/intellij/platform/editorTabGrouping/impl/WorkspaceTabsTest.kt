// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.editorTabGrouping.impl

import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectNameListener
import com.intellij.openapi.project.ex.ProjectEx
import com.intellij.openapi.workspace.WorkspaceMembersListener
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectWorkspaceFixture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.nio.file.Path

/** The folders and the editors of a frame with two member projects. */
@TestApplication
@Timeout(60)
class WorkspaceTabsTest {
  private val fixture = projectWorkspaceFixture("first", "second")

  @Test
  fun `the frame gives the folder of each open member and follows a rename and a close`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val (first, second) = setup.members
    val folders = setup.members.map(::folder)
    val lookups = frameRootLookups(setup.workspace).produceIn(CoroutineScope(coroutineContext))
    suspend fun await(condition: (FrameRootLookup) -> Boolean) {
      while (!condition(lookups.receive())) Unit
    }

    try {
      await { it.owner(folders[0]) === first && it.owner(folders[1]) === second && it.find(folder(setup.hostProject)) == null }
      (first as ProjectEx).setProjectName("Renamed")
      // the unit-test mode sends no event for the new name
      first.messageBus.syncPublisher(ProjectNameListener.TOPIC).nameChanged("Renamed")
      await { (it.findExact(folders[0]) as? FrameRootMatch.Owner)?.group?.name == "Renamed" }
      setup.closeMember(second)
      // a real workspace tells its members listeners after the close of a member
      setup.workspace.messageBus.syncPublisher(WorkspaceMembersListener.TOPIC).memberRemoved(second)
      await { it.find(folders[1].resolve("File.kt")) == null && it.owner(folders[0]) === first }
    }
    finally {
      lookups.cancel()
    }
  }

  @Test
  fun `a tab gives the editors of its own project in its window`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val file = setup.createFile(setup.members[0], "shared.txt")
    for (manager in setup.memberFileEditorManagers) manager.open(EditorOpenRequest(file, EditorTabActivation.SELECT))
    for ((project, manager) in setup.members.zip(setup.memberFileEditorManagers)) {
      val composite = checkNotNull(manager.getComposite(file))
      val window = checkNotNull(setup.workspaceFileEditorManager.windowOf(composite))
      val editors = window.editorsOf(TabFile(file, project)).first { !it.isNullOrEmpty() }
      assertEquals(composite.allEditors, editors)
      assertEquals(emptyList<Any>(), window.editorsOf(TabFile(LightVirtualFile("Other"), project)).first())
      assertNull(tabSources(file) { error("A file that tells its own source needs no editors") })
    }
  }

  private fun folder(project: Project): Path = Path.of(checkNotNull(project.basePath))

  private fun FrameRootLookup.owner(folder: Path): Project? = (find(folder.resolve("File.kt")) as? FrameRootMatch.Owner)?.project
}
