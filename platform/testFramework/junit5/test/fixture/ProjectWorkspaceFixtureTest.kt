// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework.junit5.fixture

import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.openapi.workspace.workspace
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

/** Each nested class has one workspace fixture, because the framework opens each fixture field before each test. */
@TestApplication
class ProjectWorkspaceFixtureTest {
  @Nested
  inner class NoMember {
    private val fixture = projectWorkspaceFixture()

    @Test
    fun `a workspace with no member name has no project`() {
      val setup = fixture.get()

      assertThat(setup.workspace.projects).isEmpty()
      assertThat(setup.members).isEmpty()
      assertThat(setup.hostProject.workspace).isSameAs(setup.workspace)
    }
  }

  @Nested
  inner class OneMember {
    private val fixture = projectWorkspaceFixture("lib")

    @Test
    fun `the host is the active project at the start`() {
      val setup = fixture.get()

      assertThat(IdeFrameGuests.activeProjectOf(setup.hostProject)).isSameAs(setup.hostProject)
      setup.activate(setup.members[0])
      assertThat(IdeFrameGuests.activeProjectOf(setup.hostProject)).isSameAs(setup.members[0])
    }
  }

  @Nested
  inner class TwoMembers {
    private val fixture = projectWorkspaceFixture("a", "b")

    @Test
    fun `the members are the projects of the workspace in the order of their names, without the host`() {
      val setup = fixture.get()

      assertThat(setup.members.map { it.name }).containsExactly("a", "b")
      assertThat(setup.workspace.projects).containsExactlyElementsOf(setup.members)
      assertThat(setup.workspace.projects).doesNotContain(setup.hostProject)
    }

    @Test
    fun `each member is a frame guest of the host with a file editor manager of its own`() {
      val setup = fixture.get()

      for ((member, manager) in setup.members.zip(setup.memberFileEditorManagers)) {
        assertThat(member.workspace).isSameAs(setup.workspace)
        assertThat(IdeFrameGuests.frameOwnerOf(member)).isSameAs(setup.hostProject)
        assertThat(FileEditorManager.getInstance(member)).isSameAs(manager)
        assertThat(setup.fileEditorManagerOf(member)).isSameAs(manager)
      }
      assertThat(setup.fileEditorManagerOf(setup.hostProject)).isSameAs(setup.hostFileEditorManager)
    }

    @Test
    fun `a closed member leaves the projects of the workspace`(): Unit = timeoutRunBlocking {
      val setup = fixture.get()

      setup.closeMember(setup.members[0])

      assertThat(setup.workspace.projects).containsExactly(setup.members[1])
    }
  }
}
