// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.editorTabGrouping.impl

import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.nio.file.Path

@TestApplication
class AirTabSourceTest {
  @Test
  fun `the open tab follows the live draft and then the launched session`(): Unit = timeoutRunBlocking {
    val file = Session()
    val selector = Selector()
    val paths = airTabPaths(file).produceIn(this)
    try {
      assertEquals("/a", paths.receive())
      file.draftContentState.content.value = Draft(Host(Card(Palette(Controller(selector)))))
      selector.viewState.value = Choice("/b")
      assertEquals("/b", paths.receive())
      selector.viewState.value = Choice("/c")
      assertEquals("/c", paths.receive())
      file.isPendingThread = false
      file.sessionWorkspaceId = WorkspaceId("/d")
      file.snapshotRevision.value++
      assertEquals("/d", paths.receive())
      selector.viewState.subscriptionCount.first { it == 0 }
      file.sessionWorkspaceId = WorkspaceId("/e")
      file.snapshotRevision.value++
      assertEquals("/e", paths.receive())
    }
    finally {
      paths.cancel()
    }
  }

  @Test
  fun `an unknown Air layout names no folder`(): Unit = timeoutRunBlocking {
    assertNull(airTabPaths(Any()).first())
    assertEquals(TabSource.Unavailable, airTabSources(Any()).first())
  }

  @Test
  fun `a session names its folder and a draft with no selection names none`(): Unit = timeoutRunBlocking {
    val file = Session()
    file.sessionWorkspaceId = WorkspaceId(localPath("/a"))
    assertEquals(TabSource.Known(scope = Path.of(localPath("/a"))), airTabSources(file).first())
    file.draftContentState.content.value = Draft(Host(Card(Palette(Controller(Selector(MutableStateFlow(Choice(null))))))))
    assertEquals(TabSource.Unavailable, airTabSources(file).first())
  }

  private class Session {
    val snapshotRevision = MutableStateFlow(0L)
    val draftContentState = DraftState()
    var isPendingThread = true
    var sessionWorkspaceId = WorkspaceId("/a")
  }

  private class WorkspaceId(val value: String)
  private class DraftState(val content: MutableStateFlow<Draft?> = MutableStateFlow(null))
  private class Draft(val component: Host)
  private class Host(val card: Card)
  private class Card(val content: Palette)
  private class Palette(val sessionController: Controller)
  private class Controller(val projectSelectorViewModel: Selector)
  private class Selector(val viewState: MutableStateFlow<Choice> = MutableStateFlow(Choice("/a")))
  private class Choice(val selectedPath: String?)
}
