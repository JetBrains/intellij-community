// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit.alsoWin.pyproject

import com.intellij.python.community.common.tools.ToolId
import com.intellij.python.pyproject.PY_PROJECT_TOML
import com.intellij.python.pyproject.PyProjectToml
import com.intellij.python.pyproject.model.internal.DefaultPyProjectManager
import com.intellij.python.pyproject.model.internal.discovery.DiscoveredPyProject
import com.intellij.python.pyproject.model.internal.discovery.PyProjectDiscovery
import com.intellij.python.pyproject.model.internal.discovery.ToolStructure
import com.intellij.python.pyproject.model.internal.pyProjectToml.FSWalkInfoWithToml
import com.intellij.python.pyproject.model.internal.workspaceBridge.assignNames
import com.intellij.python.pyproject.model.spi.ProjectDependencies
import com.intellij.python.pyproject.model.spi.ProjectName
import com.intellij.python.pyproject.model.spi.ProjectStructureInfo
import com.intellij.python.pyproject.model.spi.PyProjectManager
import com.intellij.python.pyproject.model.spi.PyProjectTomlProject
import com.intellij.python.pyproject.model.spi.TomlDependencySpecification
import com.intellij.python.pytools.backend.PyTool
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.packaging.PyPackageName
import com.jetbrains.python.venvReader.Directory
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/**
 * Tests [PyProjectDiscovery.compute] and [assignNames] without a project. The managers are fakes, so the tests read no disk.
 */
@TestApplication
@Subsystems.IDE
@Layers.Functional
internal class PyProjectDiscoveryTest {
  @TempDir
  lateinit var dir: Path

  private val uvTool = FakeTool("uv")
  private val pixiTool = FakeTool("pixi")

  @Test
  fun `projects with one name get unique keys and keep the natural name`(): Unit = timeoutRunBlocking(10.seconds) {
    val projects = compute(listOf("a" to "lib", "b" to "lib"))

    assertThat(projects.map { it.key.name }).containsExactly("lib", "lib@1")
    assertThat(projects.map { it.naturalName }).containsExactly("lib", "lib")
  }

  @Test
  fun `a workspace member gets the key of its workspace root`(): Unit = timeoutRunBlocking(10.seconds) {
    val uv = FakeManager(uvTool) { _, rootIndex ->
      workspace(rootIndex.getValue(dir.resolve("member")) to rootIndex.getValue(dir))
    }

    val projects = compute(listOf("" to "root", "member" to "member"), uv)

    assertThat(projects.byName("root").tools).containsExactly(ToolStructure(uvTool, null, emptySet(), emptySet()))
    assertThat(projects.byName("member").tools).containsExactly(ToolStructure(uvTool, ProjectName("root"), emptySet(), emptySet()))
  }

  @Test
  fun `each tool keeps its own workspace root and dependencies, in the order of the managers`(): Unit = timeoutRunBlocking(10.seconds) {
    val uv = FakeManager(uvTool) { _, rootIndex ->
      val member = rootIndex.getValue(dir.resolve("a/member"))
      ProjectStructureInfo(
        ProjectDependencies(mapOf(member to setOf(rootIndex.getValue(dir.resolve("lib"))))),
        mapOf(member to rootIndex.getValue(dir.resolve("a"))),
      )
    }
    val pixi = FakeManager(pixiTool) { _, rootIndex ->
      workspace(rootIndex.getValue(dir.resolve("a/member")) to rootIndex.getValue(dir.resolve("b")))
    }

    val projects = compute(listOf("a" to "uvRoot", "b" to "pixiRoot", "a/member" to "member", "lib" to "lib"), uv, pixi)

    val member = projects.byName("member")
    assertThat(member.tools).containsExactly(
      ToolStructure(uvTool, ProjectName("uvRoot"), setOf(ProjectName("lib")), emptySet()),
      ToolStructure(pixiTool, ProjectName("pixiRoot"), emptySet(), emptySet()),
    )
    assertThat(member.dependencies).isEmpty()
    assertThat(member.allDependencies()).containsExactly(ProjectName("lib"))
  }

  @Test
  fun `a dependency of a tool section belongs to that tool, and a declared one to no tool`(): Unit = timeoutRunBlocking(10.seconds) {
    val uv = FakeManager(uvTool, specifications = listOf(TomlDependencySpecification.PathDependency("tool.uv.sources"))) { _, _ -> null }
    val appToml = """
      [project]
      name = "app"
      version = "0.1.0"
      dependencies = ["declared @ ${dir.resolve("declared").toUri()}"]

      [tool.uv.sources]
      fromUv = { path = "../fromUv" }
    """.trimIndent()

    val projects = compute(listOf("app" to appToml, "declared" to toml("declared"), "fromUv" to toml("fromUv")), uv)

    val app = projects.byName("app")
    assertThat(app.dependencies).containsExactly(ProjectName("declared"))
    assertThat(app.tools).containsExactly(ToolStructure(uvTool, null, setOf(ProjectName("fromUv")), emptySet()))
  }

  @Test
  fun `a dependency on a project with a suffix holds its key`(): Unit = timeoutRunBlocking(10.seconds) {
    val uv = FakeManager(uvTool) { _, rootIndex ->
      val app = rootIndex.getValue(dir.resolve("app"))
      ProjectStructureInfo(ProjectDependencies(mapOf(app to setOf(rootIndex.getValue(dir.resolve("b"))))), emptyMap())
    }

    val projects = compute(listOf("a" to "lib", "app" to "app", "b" to "lib"), uv)

    assertThat(projects.byName("app").tools.single().dependencies).containsExactly(ProjectName("lib@1"))
  }

  @Test
  fun `a module of the user takes the name, and the dependencies and workspace roots follow the new name`() {
    val lib = discovered("lib", "lib", "lib")
    val app = discovered("app", "app", "app", tools = listOf(ToolStructure(uvTool, ProjectName("lib"), setOf(ProjectName("lib")), emptySet())))

    val entries = assignNames(listOf(lib, app), existingPythonNames = emptyMap(), allModuleNames = setOf("lib"))

    val entryOfLib = entries.single { it.root == lib.root }
    val entryOfApp = entries.single { it.root == app.root }
    assertThat(entryOfLib.name).isEqualTo(ProjectName("lib@1"))
    assertThat(entryOfApp.dependencies).containsExactly(ProjectName("lib@1"))
    assertThat(entryOfApp.workspaceRoots).isEqualTo(mapOf(ToolId("uv") to ProjectName("lib@1")))
  }

  @Test
  fun `a module keeps its suffix while the natural name is taken`() {
    val first = discovered("a", "lib", "lib")
    val second = discovered("b", "lib@1", "lib")

    val entries = assignNames(
      listOf(first, second),
      existingPythonNames = mapOf(first.root to "lib@1", second.root to "lib"),
      allModuleNames = setOf("lib", "lib@1"),
    )

    assertThat(entries.single { it.root == first.root }.name).isEqualTo(ProjectName("lib@1"))
    assertThat(entries.single { it.root == second.root }.name).isEqualTo(ProjectName("lib"))
  }

  /**
   * Computes the projects of `pyproject.toml` files in the directories of [dirsAndContents]. A content without a line
   * break is a project name, see [toml].
   */
  private suspend fun compute(dirsAndContents: List<Pair<String, String>>, vararg managers: PyProjectManager): List<DiscoveredPyProject> {
    val files = dirsAndContents.associate { (relativeDir, content) ->
      val text = if ('\n' in content) content else toml(content)
      dir.resolve(relativeDir).resolve(PY_PROJECT_TOML) to PyProjectToml.parse(text, relativeDir)!!
    }
    return PyProjectDiscovery.compute(FSWalkInfoWithToml(files), managers.toList())
  }

  private fun toml(name: String): String = "[project]\nname = \"$name\"\nversion = \"0.1.0\"\n"

  private fun discovered(relativeDir: String, key: String, naturalName: String, tools: List<ToolStructure> = emptyList()): DiscoveredPyProject =
    DiscoveredPyProject(ProjectName(key), naturalName, dir.resolve(relativeDir), emptySet(), emptySet(), tools)
}

private fun List<DiscoveredPyProject>.byName(naturalName: String): DiscoveredPyProject = single { it.naturalName == naturalName }

private fun workspace(memberToRoot: Pair<ProjectName, ProjectName>): ProjectStructureInfo =
  ProjectStructureInfo(ProjectDependencies(emptyMap()), mapOf(memberToRoot))

private class FakeTool(name: String) : PyTool {
  override val packageName: PyPackageName = PyPackageName.from(name)
}

/** A manager of [tool] that reports the [structure]. The other members come from the default manager. */
private class FakeManager(
  override val tool: PyTool,
  private val specifications: List<TomlDependencySpecification> = emptyList(),
  private val structure: (Map<ProjectName, PyProjectTomlProject>, Map<Directory, ProjectName>) -> ProjectStructureInfo?,
) : PyProjectManager by DefaultPyProjectManager() {
  override fun getTomlDependencySpecifications(): List<TomlDependencySpecification> = specifications

  override suspend fun getProjectStructure(
    entries: Map<ProjectName, PyProjectTomlProject>,
    rootIndex: Map<Directory, ProjectName>,
  ): ProjectStructureInfo? = structure(entries, rootIndex)
}
