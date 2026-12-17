// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.roots

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.workspace.LegacyWorkspaceHostApi
import com.intellij.openapi.workspace.Workspace
import com.intellij.openapi.workspace.WorkspaceManager
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.channels.EelDelicateApi
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.setEelDescriptor
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.replaceService
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/**
 * The Eel environments in which [isInEelEnvironmentOf] accepts a root for a project.
 *
 * A host project has no content, and its own descriptor is local. The test gives the members fake environments,
 * because the test has no second path root.
 */
@TestApplication
@OptIn(EelDelicateApi::class, LegacyWorkspaceHostApi::class)
internal class GitRootEnvironmentTest {
  @TestDisposable
  private lateinit var disposable: Disposable

  private val hostFixture = projectFixture()
  private val memberFixture = projectFixture()
  private val localMemberFixture = projectFixture()
  private val standaloneFixture = projectFixture()
  private val openingFixture = projectFixture()

  private val memberEnvironment = fakeEnvironment("member")
  private val thirdEnvironment = fakeEnvironment("third")
  private val standaloneEnvironment = fakeEnvironment("standalone")
  private val openingEnvironment = fakeEnvironment("opening")

  @Test
  fun `a standalone project accepts a root of its own environment only`() {
    val standalone = standaloneFixture.get().apply { setEelDescriptor(standaloneEnvironment) }
    useWorkspaces(standalone to workspace(standalone, listOf(standalone)))

    assertNull(getOpenMembersOfHostProject(standalone))
    assertTrue(accepts(standalone, standaloneEnvironment))
    assertFalse(accepts(standalone, LocalEelDescriptor))
    assertFalse(accepts(standalone, memberEnvironment))
  }

  @Test
  fun `a host accepts a root of the environment of an open member only`() {
    val host = hostFixture.get()
    val member = memberFixture.get().apply { setEelDescriptor(memberEnvironment) }
    useWorkspaces(host to workspace(host, listOf(member)))

    assertSame(member, getOpenMembersOfHostProject(host)?.single())
    assertTrue(accepts(host, memberEnvironment))
    assertFalse(accepts(host, thirdEnvironment))
    assertFalse(accepts(host, LocalEelDescriptor))
  }

  @Test
  fun `a host accepts a local root when an open member is local`() {
    val host = hostFixture.get()
    val member = memberFixture.get().apply { setEelDescriptor(memberEnvironment) }
    val localMember = localMemberFixture.get()
    useWorkspaces(host to workspace(host, listOf(member, localMember)))

    assertTrue(accepts(host, LocalEelDescriptor))
    assertTrue(accepts(host, memberEnvironment))
    assertFalse(accepts(host, thirdEnvironment))
  }

  @Test
  fun `a host with no open member accepts no root`() {
    val host = hostFixture.get()
    useWorkspaces(host to workspace(host, emptyList()))

    assertFalse(accepts(host, LocalEelDescriptor))
    assertFalse(accepts(host, memberEnvironment))
  }

  @Test
  fun `a member accepts a root of its own environment only`() {
    val host = hostFixture.get()
    val member = memberFixture.get().apply { setEelDescriptor(memberEnvironment) }
    val other = localMemberFixture.get()
    val workspace = workspace(host, listOf(member, other))
    useWorkspaces(host to workspace, member to workspace, other to workspace)

    assertNull(getOpenMembersOfHostProject(member))
    assertTrue(accepts(member, memberEnvironment))
    assertFalse(accepts(member, LocalEelDescriptor))
    assertFalse(accepts(member, thirdEnvironment))
  }

  @Test
  fun `a member that is still opening is a normal project`() {
    val host = hostFixture.get()
    val member = memberFixture.get().apply { setEelDescriptor(memberEnvironment) }
    val opening = openingFixture.get().apply { setEelDescriptor(openingEnvironment) }
    val workspace = workspace(host, listOf(member))
    useWorkspaces(host to workspace, member to workspace, opening to workspace)

    assertNull(getOpenMembersOfHostProject(opening))
    assertTrue(accepts(opening, openingEnvironment))
    assertFalse(accepts(opening, memberEnvironment))
    assertFalse(accepts(opening, LocalEelDescriptor))
  }

  private fun accepts(project: Project, rootDescriptor: EelDescriptor): Boolean {
    return isInEelEnvironmentOf(project, rootDescriptor)
  }

  private fun useWorkspaces(vararg workspaces: Pair<Project, Workspace>) {
    val original = ApplicationManager.getApplication().service<WorkspaceManager>()
    val byProject = workspaces.toMap()
    ApplicationManager.getApplication().replaceService(WorkspaceManager::class.java, object : WorkspaceManager {
      override fun getWorkspace(project: Project): Workspace = byProject[project] ?: original.getWorkspace(project)
    }, disposable)
  }

  private fun workspace(host: Project, members: List<Project>): Workspace {
    val workspace = mock(Workspace::class.java)
    `when`(workspace.projects).thenReturn(members)
    `when`(workspace.hostProject).thenReturn(host)
    return workspace
  }

  private fun fakeEnvironment(id: String): EelDescriptor = object : EelDescriptor {
    override val name: String = "git-root-checker-test-environment-$id"
    override val osFamily = LocalEelDescriptor.osFamily
  }
}
