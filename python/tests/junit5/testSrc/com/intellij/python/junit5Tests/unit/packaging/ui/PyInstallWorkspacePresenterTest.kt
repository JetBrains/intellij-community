// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit.packaging.ui

import com.intellij.python.pyproject.model.spi.ProjectName
import com.intellij.python.pyproject.PyDependencyGroup
import com.jetbrains.python.packaging.management.PyWorkspaceMember
import com.jetbrains.python.packaging.management.PythonWorkspaceSupport
import com.jetbrains.python.packaging.toolwindow.ui.PyInstallWorkspaceState
import com.jetbrains.python.project.PyProject
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock

internal class PyInstallWorkspacePresenterTest {

  private fun member(name: String) = PyWorkspaceMember(name)
  private fun group(name: String) = PyDependencyGroup(name)

  @Test
  fun `empty workspace with sdk module name synthesises a fallback member`() {
    val state = PyInstallWorkspaceState.compute(
      members = emptyList(),
      groupsByMember = mapOf(member("ignored") to listOf(group("dev"))),
      pyProjectMap = emptyMap(),
      sdkModuleName = "my-project",
      sdkPyProject = null,
      preselectModuleName = null,
    )

    val fallback = state.availableModules.single()
    assertEquals("my-project", fallback.name)
    assertEquals(fallback, state.selectedModule)
    assertNull(state.displayModuleName)
    assertEquals(listOf(group("dev")), state.moduleGroups[fallback])
    assertTrue(state.memberToPyProjectMap.isEmpty(), "no sdkPyProject means no member→Python project mapping")
  }

  @Test
  fun `empty workspace without sdk module name produces empty state`() {
    val state = PyInstallWorkspaceState.compute(
      members = emptyList(),
      groupsByMember = emptyMap(),
      pyProjectMap = emptyMap(),
      sdkModuleName = null,
      sdkPyProject = null,
      preselectModuleName = null,
    )

    assertTrue(state.availableModules.isEmpty())
    assertNull(state.selectedModule)
  }

  @Test
  fun `sdkModuleName triggers the synthetic-fallback path regardless of preselect`() {
    // moduleMap is empty AND sdkModuleName is non-null, so the function short-circuits to the
    // synthetic-member fallback before consulting preselectModuleName. Documents the precedence
    // explicitly so a future reader doesn't expect preselect to win in this branch.
    val main = member("main")
    val tests = member("tests")
    val state = PyInstallWorkspaceState.compute(
      members = listOf(main, tests),
      groupsByMember = emptyMap(),
      pyProjectMap = emptyMap(),
      sdkModuleName = "main",
      sdkPyProject = null,
      preselectModuleName = "tests",
    )

    val synthetic = state.availableModules.single()
    assertEquals("main", synthetic.name)
    assertEquals(synthetic, state.selectedModule)
  }

  @Test
  fun `unknown preselect name falls back to first member`() {
    val main = member("main")
    val tests = member("tests")
    val state = PyInstallWorkspaceState.compute(
      members = listOf(main, tests),
      groupsByMember = emptyMap(),
      pyProjectMap = emptyMap(),
      sdkModuleName = null,
      sdkPyProject = null,
      preselectModuleName = "missing",
    )

    assertEquals(main, state.selectedModule, "first member is the documented fallback")
  }

  private class FakeWorkspace(
    private val membersByQuery: Map<String, List<PyWorkspaceMember>> = emptyMap(),
    private val groupsByQuery: Map<String, Map<PyWorkspaceMember, List<PyDependencyGroup>>> = emptyMap(),
    private val pyProjectByMember: Map<PyWorkspaceMember, PyProject> = emptyMap(),
    var lastQueryName: String? = null,
  ) : PythonWorkspaceSupport {
    override suspend fun getWorkspaceMembers(projectName: ProjectName): List<PyWorkspaceMember> {
      lastQueryName = projectName.name
      return membersByQuery[projectName.name] ?: emptyList()
    }
    override suspend fun getDependencyGroups(projectName: ProjectName): Map<PyWorkspaceMember, List<PyDependencyGroup>> =
      groupsByQuery[projectName.name] ?: emptyMap()
    override suspend fun resolvePyProject(member: PyWorkspaceMember): PyProject? = pyProjectByMember[member]
  }

  @Test
  fun `loadWorkspaceState queries workspace under sdkModuleName when present`() = runTest {
    val main = member("main")
    val workspace = FakeWorkspace(membersByQuery = mapOf("main" to listOf(main)))

    val state = PyInstallWorkspaceState.load(
      workspace = workspace,
      projectFallbackName = "fallback-project",
      sdkModuleName = "main",
      sdkPyProject = null,
      preselectModuleName = null,
    )

    assertEquals("main", workspace.lastQueryName)
    assertEquals(listOf(main), state.availableModules)
    assertEquals(main, state.selectedModule)
  }

  @Test
  fun `loadWorkspaceState falls back to projectFallbackName when sdkModuleName is null`() = runTest {
    val workspace = FakeWorkspace()

    PyInstallWorkspaceState.load(
      workspace = workspace,
      projectFallbackName = "project-X",
      sdkModuleName = null,
      sdkPyProject = null,
      preselectModuleName = null,
    )

    assertEquals("project-X", workspace.lastQueryName)
  }

  @Test
  fun `loadWorkspaceState returns empty state when workspace support is null`() = runTest {
    val state = PyInstallWorkspaceState.load(
      workspace = null,
      projectFallbackName = "anything",
      sdkModuleName = null,
      sdkPyProject = null,
      preselectModuleName = null,
    )

    assertTrue(state.availableModules.isEmpty())
    assertNull(state.selectedModule)
    assertTrue(state.memberToPyProjectMap.isEmpty())
  }

  @Test
  fun `loadWorkspaceState carries dependency groups returned by workspace`() = runTest {
    val main = member("main")
    val groups = mapOf(main to listOf(group("dev")))
    val workspace = FakeWorkspace(
      membersByQuery = mapOf("main" to listOf(main)),
      groupsByQuery = mapOf("main" to groups),
    )

    val state = PyInstallWorkspaceState.load(
      workspace = workspace,
      projectFallbackName = "ignored",
      sdkModuleName = "main",
      sdkPyProject = null,
      preselectModuleName = null,
    )

    assertEquals(groups, state.moduleGroups)
  }

  @Test
  fun `sdkPyProject outside workspace members is prepended so root is selectable`() {
    // Repo-root project with its own venv while a uv workspace sits in a sub-project.
    // Workspace returns only the sub-projects, so without this fold the root sub-project is
    // missing from the dropdown and the user cannot install into it.
    val rootPy = mock(PyProject::class.java)
    val subA = member("sub-a")
    val subB = member("sub-b")
    val subAPy = mock(PyProject::class.java)
    val subBPy = mock(PyProject::class.java)

    val state = PyInstallWorkspaceState.compute(
      members = listOf(subA, subB),
      groupsByMember = emptyMap(),
      pyProjectMap = mapOf(subA to subAPy, subB to subBPy),
      sdkModuleName = "root",
      sdkPyProject = rootPy,
      preselectModuleName = null,
    )

    assertThat(state.availableModules.map { it.name }).containsExactly("root", "sub-a", "sub-b")
    assertThat(state.selectedModule).isEqualTo(state.availableModules.first())
    assertThat(state.memberToPyProjectMap[state.availableModules.first()]).isSameAs(rootPy)
  }

  @Test
  fun `sdkPyProject already in workspace members is not duplicated by reference`() {
    val sdkPy = mock(PyProject::class.java)
    val main = member("main")
    val state = PyInstallWorkspaceState.compute(
      members = listOf(main),
      groupsByMember = emptyMap(),
      pyProjectMap = mapOf(main to sdkPy),
      sdkModuleName = "main",
      sdkPyProject = sdkPy,
      preselectModuleName = null,
    )

    assertThat(state.availableModules).containsExactly(main)
    assertThat(state.selectedModule).isEqualTo(main)
  }

  @Test
  fun `prepended sdkPyProject carries its own dependency groups into moduleGroups`() {
    val rootPy = mock(PyProject::class.java)
    val subA = member("sub-a")
    val subAPy = mock(PyProject::class.java)
    val workspaceGroups = mapOf(subA to listOf(group("dev")))

    val state = PyInstallWorkspaceState.compute(
      members = listOf(subA),
      groupsByMember = workspaceGroups,
      pyProjectMap = mapOf(subA to subAPy),
      sdkModuleName = "root",
      sdkPyProject = rootPy,
      sdkPyProjectGroups = listOf(group("main"), group("docs")),
      preselectModuleName = null,
    )

    val root = state.availableModules.first()
    assertThat(root.name).isEqualTo("root")
    assertThat(state.moduleGroups[root]).containsExactly(group("main"), group("docs"))
    assertThat(state.moduleGroups[subA]).containsExactly(group("dev"))
  }

  @Test
  fun `sdkPyProject whose normalized name matches the same PyProject is deduped`() {
    // Workspace returns a member whose normalized name matches the SDK's AND resolves to the same
    // PyProject instance. Prepending would duplicate the dropdown row, so the match is a dedup signal.
    val sharedPy = mock(PyProject::class.java)
    val main = member("pkg-root")
    val state = PyInstallWorkspaceState.compute(
      members = listOf(main),
      groupsByMember = emptyMap(),
      pyProjectMap = mapOf(main to sharedPy),
      sdkModuleName = "pkg_root",
      sdkPyProject = sharedPy,
      preselectModuleName = null,
    )

    assertThat(state.availableModules).containsExactly(main)
    assertThat(state.selectedModule).isEqualTo(main)
  }

  @Test
  fun `sdkPyProject whose normalized name collides with a different PyProject is still included`() {
    // A different project whose name differs only by hyphen vs underscore must not be hidden by
    // the SDK entry's name-dedup: the collision happens when two sub-projects share normalized
    // names but are genuinely distinct in the workspace.
    val workspacePy = mock(PyProject::class.java)
    val sdkPy = mock(PyProject::class.java)
    val main = member("pkg-root")
    val state = PyInstallWorkspaceState.compute(
      members = listOf(main),
      groupsByMember = emptyMap(),
      pyProjectMap = mapOf(main to workspacePy),
      sdkModuleName = "pkg_root",
      sdkPyProject = sdkPy,
      preselectModuleName = null,
    )

    assertThat(state.availableModules.map { it.name }).containsExactly("pkg_root", "pkg-root")
    assertThat(state.memberToPyProjectMap[state.availableModules[0]]).isEqualTo(sdkPy)
    assertThat(state.memberToPyProjectMap[state.availableModules[1]]).isEqualTo(workspacePy)
  }

  @Test
  fun `member without PyProject whose name matches SDK is treated as same project`() {
    val sdkPy = mock(PyProject::class.java)
    val sibling = member("sibling")
    val siblingPy = mock(PyProject::class.java)
    val nameless = member("pkg-root")
    val state = PyInstallWorkspaceState.compute(
      members = listOf(sibling, nameless),
      groupsByMember = emptyMap(),
      pyProjectMap = mapOf(sibling to siblingPy),
      sdkModuleName = "pkg_root",
      sdkPyProject = sdkPy,
      preselectModuleName = null,
    )

    assertThat(state.availableModules).containsExactly(sibling, nameless)
  }

  @Test
  fun `groupsByMember and moduleMap pass through untouched`() {
    val main = member("main")
    val groups = mapOf(main to listOf(group("dev"), group("test")))
    val state = PyInstallWorkspaceState.compute(
      members = listOf(main),
      groupsByMember = groups,
      pyProjectMap = emptyMap(),
      sdkModuleName = null,
      sdkPyProject = null,
      preselectModuleName = null,
    )

    assertEquals(groups, state.moduleGroups)
    assertTrue(state.memberToPyProjectMap.isEmpty())
  }
}
