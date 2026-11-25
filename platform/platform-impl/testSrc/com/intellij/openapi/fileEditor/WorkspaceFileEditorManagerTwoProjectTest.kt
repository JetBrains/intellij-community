// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.fileEditor.workspace.WorkspaceFileEditorManager
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.openapi.workspace.LegacyWorkspaceHostApi
import com.intellij.openapi.workspace.workspace
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.twoProjectWorkspaceFixture
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

// FIXME[khb]: per-project workaround, will be removed
//  The future form: the two projects share one tree, and each assertion with the comment `one tree per project` changes.
/**
 * The workspace manager with two real project managers.
 * An assertion with the comment `one tree per project` holds while each project has a tree of its own.
 */
@TestApplication
@Suppress("DEPRECATION")
internal class WorkspaceFileEditorManagerTwoProjectTest {
  private val fixture = twoProjectWorkspaceFixture()

  @Test
  @OptIn(LegacyWorkspaceHostApi::class)
  fun `two managers register in one workspace manager`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val host = setup.hostProject
    val member = setup.memberProject

    assertThat(member.workspace).isSameAs(host.workspace)
    assertThat(setup.workspace.hostProject).isSameAs(host)
    assertThat(setup.workspace.projects).containsExactly(host, member)
    assertThat(IdeFrameGuests.frameOwnerOf(member)).isSameAs(host)
    assertThat(host.name).isEqualTo("app")
    assertThat(member.name).isEqualTo("lib")
    assertThat(WorkspaceFileEditorManager.getInstance(member)).isSameAs(setup.workspaceManager)

    val hostSplitters = setup.hostManager.getAllSplitters()
    val memberSplitters = setup.memberManager.getAllSplitters()
    assertThat(setup.workspaceManager.getAllSplitters()).isEqualTo(hostSplitters)
    setup.activate(member)
    assertThat(setup.workspaceManager.getAllSplitters()).isEqualTo(memberSplitters)
    assertThat(hostSplitters).doesNotContainAnyElementsOf(memberSplitters) // one tree per project
  }
}
