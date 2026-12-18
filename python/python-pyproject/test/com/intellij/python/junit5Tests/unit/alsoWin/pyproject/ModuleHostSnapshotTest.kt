// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit.alsoWin.pyproject

import com.intellij.openapi.module.ModuleManager
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.entities.ContentRootEntity
import com.intellij.platform.workspace.jps.entities.DependencyScope
import com.intellij.platform.workspace.jps.entities.ExcludeUrlEntity
import com.intellij.platform.workspace.jps.entities.ModuleDependency
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.ModuleEntityBuilder
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.platform.workspace.jps.entities.ModuleTypeId
import com.intellij.platform.workspace.jps.entities.SourceRootEntity
import com.intellij.platform.workspace.jps.entities.SourceRootTypeId
import com.intellij.platform.workspace.jps.entities.modifyContentRootEntity
import com.intellij.platform.workspace.storage.entities
import com.intellij.platform.workspace.storage.url.VirtualFileUrl
import com.intellij.python.pyproject.model.evolution.PyInterpreterLibraryEntitySource
import com.intellij.python.pyproject.model.internal.graph.NodeKey
import com.intellij.python.pyproject.model.internal.host.module.ModuleHost
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.PlatformUtils
import com.intellij.util.io.createDirectories
import com.intellij.workspaceModel.ide.NonPersistentEntitySource
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.sdk.internal.PYTHON_MODULE_ID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Path
import com.intellij.python.pyproject.model.evolution.EvoPyProjectModel
import kotlinx.coroutines.flow.first

/** Tests the graph that [ModuleHost] reads from the modules of the workspace model. */
@TestApplication
@Subsystems.IDE
@Layers.Functional
internal class ModuleHostSnapshotTest {
  private val pathFixture = tempPathFixture()
  private val projectFixture = projectFixture(pathFixture)

  private val source = NonPersistentEntitySource

  private lateinit var workspaceModel: WorkspaceModel
  private lateinit var host: ModuleHost

  /** Two Python modules without an interpreter, as an importer such as Bazel writes them. `app` depends on `lib`. */
  @BeforeEach
  fun createModules(): Unit = timeoutRunBlocking {
    workspaceModel = projectFixture.get().workspaceModel
    host = ModuleHost(projectFixture.get())
    workspaceModel.update("test setup") { storage ->
      storage addEntity pythonModule("lib", emptyList())
      storage addEntity pythonModule("app", listOf(ModuleDependency(ModuleId("lib"), false, DependencyScope.COMPILE, false))) {
        contentRoots = listOf(ContentRootEntity(urlOf("app"), emptyList(), source) {
          sourceRoots = listOf(SourceRootEntity(urlOf("app/src"), SourceRootTypeId("java-source"), source))
          excludedUrls = listOf(ExcludeUrlEntity(urlOf("app/.venv"), source))
        })
      }
    }
  }

  @Test
  fun `a Python module without an interpreter is a project with its roots and its dependencies`() {
    val graph = host.currentSnapshot.read().graph

    assertThat(graph.projects.map { it.name }).containsExactlyInAnyOrder("lib", "app")
    val app = graph.projects.single { it.name == "app" }
    val appKey: NodeKey = NodeKey.Module(ModuleId("app"))
    assertThat(app.key).isEqualTo(appKey)
    assertThat(app.baseDir).isEqualTo(pathOf("app"))
    assertThat(app.sourceRoots).containsExactly(pathOf("app/src"))
    assertThat(app.excludedRoots).containsExactly(pathOf("app/.venv"))
    assertThat(app.dependencies).containsExactly(NodeKey.Module(ModuleId("lib")))
    assertThat(app.interpreter).isNull()
  }

  @Test
  fun `the snapshot of the model states the dependencies of a project`(): Unit = timeoutRunBlocking {
    val snapshot = EvoPyProjectModel.getInstance(projectFixture.get()).snapshotFlow()
      .first { snapshot -> snapshot.evoPyProjects.any { it.pyProject.name == "app" } }

    val app = snapshot.evoPyProjects.single { it.pyProject.name == "app" }
    assertThat(app.dependencies.map { it.name }).containsExactly("lib")
  }

  @Test
  fun `a source root of the interpreter leaves the graph equal`(): Unit = timeoutRunBlocking {
    val before = host.currentSnapshot.read()

    workspaceModel.update("add the source root of the interpreter") { storage ->
      val root = storage.entities<ContentRootEntity>().single { it.url == urlOf("app") }
      storage.modifyContentRootEntity(root) {
        sourceRoots += SourceRootEntity(urlOf("app/.venv/lib"), SourceRootTypeId("java-source"), PyInterpreterLibraryEntitySource)
      }
    }
    val after = host.currentSnapshot.read()

    assertThat(after.version).isGreaterThan(before.version)
    assertThat(after.isSameAs(before)).isTrue()
  }

  @Test
  fun `a module added again with the same name gives another read`(): Unit = timeoutRunBlocking {
    val before = host.currentSnapshot.read()

    workspaceModel.update("remove the module") { storage ->
      storage.removeEntity(storage.entities<ModuleEntity>().single { it.name == "lib" })
    }
    workspaceModel.update("add the module again") { storage ->
      storage addEntity pythonModule("lib", emptyList())
    }
    val after = host.currentSnapshot.read()

    assertThat(after.graph).isEqualTo(before.graph)
    assertThat(after.isSameAs(before)).describedAs("the read holds a new module, so it must be published").isFalse()
  }

  @Test
  fun `the projects come in the order of the modules`() {
    val modules = ModuleManager.getInstance(projectFixture.get()).modules.toList()

    assertThat(host.currentSnapshot.pyProjects().map { it.platformModule }).isEqualTo(modules)
  }

  @Test
  fun `a module that names itself is no dependency of itself`(): Unit = timeoutRunBlocking {
    workspaceModel.update("add a module that depends on itself two times") { storage ->
      storage addEntity pythonModule("loop", listOf(
        ModuleDependency(ModuleId("loop"), false, DependencyScope.COMPILE, false),
        ModuleDependency(ModuleId("loop"), false, DependencyScope.TEST, false),
        ModuleDependency(ModuleId("lib"), false, DependencyScope.COMPILE, false),
      ))
    }

    val loop = host.currentSnapshot.read().graph.projects.single { it.name == "loop" }

    assertThat(loop.dependencies).containsExactly(NodeKey.Module(ModuleId("lib")))
  }

  @Test
  fun `a module that is no Python project is a candidate at its content root, without dependencies`(): Unit = timeoutRunBlocking {
    assumeFalse(PlatformUtils.isPyCharm(), "In PyCharm each module with a content root is a Python project")
    workspaceModel.update("add modules of another type") { storage ->
      storage addEntity ModuleEntity("plain", listOf(ModuleDependency(ModuleId("lib"), false, DependencyScope.COMPILE, false)), source) {
        contentRoots = listOf(ContentRootEntity(urlOf("plain"), emptyList(), source))
      }
      storage addEntity ModuleEntity("rootless", emptyList(), source)
    }
    val moduleManager = ModuleManager.getInstance(projectFixture.get())
    val plain = moduleManager.findModuleByName("plain")!!
    val snapshot = host.currentSnapshot

    assertThat(snapshot.pyProjectOf(plain)).isNull()
    val candidate = checkNotNull(snapshot.candidateOf(plain))
    assertThat(candidate.baseDir).isEqualTo(pathOf("plain"))
    assertThat(candidate.platformModule).isEqualTo(plain)
    assertThat(snapshot.dependenciesOf(candidate)).describedAs("a module that is no Python project has no Python dependencies").isEmpty()
    assertThat(snapshot.candidateOf(moduleManager.findModuleByName("rootless")!!)).describedAs("a candidate needs a content root").isNull()
    assertThat(snapshot.pyProjects().map { it.name }).containsExactlyInAnyOrder("lib", "app")
  }

  private fun pythonModule(name: String, dependencies: List<ModuleDependency>, init: (ModuleEntityBuilder.() -> Unit)? = null): ModuleEntityBuilder =
    ModuleEntity(name, dependencies, source) {
      type = ModuleTypeId(PYTHON_MODULE_ID)
      contentRoots = listOf(ContentRootEntity(urlOf(name), emptyList(), source))
      init?.invoke(this)
    }

  private fun pathOf(name: String): Path = pathFixture.get().resolve(name)

  private fun urlOf(name: String): VirtualFileUrl =
    workspaceModel.getVirtualFileUrlManager().getOrCreateFromUrl("file://" + pathOf(name).createDirectories())
}
