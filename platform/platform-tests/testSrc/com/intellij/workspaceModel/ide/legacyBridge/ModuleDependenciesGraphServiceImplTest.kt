// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide.legacyBridge

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.roots.DependencyScope
import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.impl.WorkspaceModelInternal
import com.intellij.platform.workspace.jps.entities.InheritedSdkDependency
import com.intellij.platform.workspace.jps.entities.LibraryDependency
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.SdkDependency
import com.intellij.projectModel.ModuleDependenciesGraphService
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.rules.ProjectModelExtension
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.entry
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

@TestApplication
class ModuleDependenciesGraphServiceImplTest {
  @JvmField
  @RegisterExtension
  val projectModel: ProjectModelExtension = ProjectModelExtension()

  private val graph: ModuleDependenciesGraphService
    get() = ModuleDependenciesGraphService.getInstance(projectModel.project)

  @Test
  fun `single module with no dependencies`() {
    val moduleA = projectModel.createModule("module-a").findModuleEntity()!!

    val exportedGraph = graph.getModuleDependenciesGraph()

    assertThat(exportedGraph.getModuleDependants(moduleA).toList())
      .describedAs("Module with no dependencies should have no incoming edges")
      .isEmpty()
  }

  @Test
  fun `linear chain with all exported dependencies`() {
    // A ← B (exported) ← C (exported)
    val moduleA = projectModel.createModule("module-a")
    val moduleB = projectModel.createModule("module-b")
    val moduleC = projectModel.createModule("module-c")

    ModuleRootModificationUtil.addDependency(moduleB, moduleA, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(moduleC, moduleB, DependencyScope.COMPILE, true)

    val exportedGraph = graph.getModuleDependenciesGraph()
    val moduleAEntity = moduleA.findModuleEntity()!!
    val moduleBEntity = moduleB.findModuleEntity()!!

    assertThat(exportedGraph.getModuleDependants(moduleAEntity).map { it.name }.toList())
      .describedAs("Module A should have B and C as transitive dependents (both exported)")
      .containsExactlyInAnyOrder("module-b", "module-c")

    assertThat(exportedGraph.getModuleDependants(moduleBEntity).map { it.name }.toList())
      .describedAs("Module B should have C as dependent")
      .containsExactlyInAnyOrder("module-c")
  }

  @Test
  fun `non-exported dependency breaks transitive chain`() {
    // A ← B (NOT exported) ← C (exported)
    val moduleA = projectModel.createModule("module-a")
    val moduleB = projectModel.createModule("module-b")
    val moduleC = projectModel.createModule("module-c")

    ModuleRootModificationUtil.addDependency(moduleB, moduleA, DependencyScope.COMPILE, false)
    ModuleRootModificationUtil.addDependency(moduleC, moduleB, DependencyScope.COMPILE, true)

    val exportedGraph = graph.getModuleDependenciesGraph()
    val moduleAEntity = moduleA.findModuleEntity()!!
    val moduleBEntity = moduleB.findModuleEntity()!!

    assertThat(exportedGraph.getModuleDependants(moduleAEntity).map { it.name }.toList())
      .describedAs("Module A should only have B (C can't reach A transitively because B doesn't export A)")
      .containsExactlyInAnyOrder("module-b")

    assertThat(exportedGraph.getModuleDependants(moduleBEntity).map { it.name }.toList())
      .describedAs("Module B should have C as dependent")
      .containsExactlyInAnyOrder("module-c")
  }

  @Test
  fun `diamond dependency with all exported`() {
    // A ← B (exported) ← D (exported)
    // A ← C (exported) ← D (exported)
    val moduleA = projectModel.createModule("module-a")
    val moduleB = projectModel.createModule("module-b")
    val moduleC = projectModel.createModule("module-c")
    val moduleD = projectModel.createModule("module-d")

    ModuleRootModificationUtil.addDependency(moduleB, moduleA, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(moduleC, moduleA, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(moduleD, moduleB, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(moduleD, moduleC, DependencyScope.COMPILE, true)

    val exportedGraph = graph.getModuleDependenciesGraph()
    val moduleAEntity = moduleA.findModuleEntity()!!

    assertThat(exportedGraph.getModuleDependants(moduleAEntity).map { it.name }.toList())
      .describedAs("Module A should have B, C, and D as dependents (all paths exported)")
      .containsExactlyInAnyOrder("module-b", "module-c", "module-d")
  }

  @Test
  fun `diamond dependency with mixed export flags`() {
    // A ← B (exported) ← D (exported)
    // A ← C (NOT exported) ← D (exported)
    val moduleA = projectModel.createModule("module-a")
    val moduleB = projectModel.createModule("module-b")
    val moduleC = projectModel.createModule("module-c")
    val moduleD = projectModel.createModule("module-d")

    ModuleRootModificationUtil.addDependency(moduleB, moduleA, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(moduleC, moduleA, DependencyScope.COMPILE, false)
    ModuleRootModificationUtil.addDependency(moduleD, moduleB, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(moduleD, moduleC, DependencyScope.COMPILE, true)

    val exportedGraph = graph.getModuleDependenciesGraph()
    val moduleAEntity = moduleA.findModuleEntity()!!
    val moduleCEntity = moduleC.findModuleEntity()!!

    assertThat(exportedGraph.getModuleDependants(moduleAEntity).map { it.name }.toList())
      .describedAs("Module A should have B, C, and D (D reaches A via B's exported path)")
      .containsExactlyInAnyOrder("module-b", "module-c", "module-d")

    assertThat(exportedGraph.getModuleDependants(moduleCEntity).map { it.name }.toList())
      .describedAs("Module C should only have D (no transitive propagation because C doesn't export A)")
      .containsExactlyInAnyOrder("module-d")
  }

  @Test
  fun `multiple independent dependency chains`() {
    // Chain 1: A ← B (exported)
    // Chain 2: C ← D (exported)
    val moduleA = projectModel.createModule("module-a")
    val moduleB = projectModel.createModule("module-b")
    val moduleC = projectModel.createModule("module-c")
    val moduleD = projectModel.createModule("module-d")

    ModuleRootModificationUtil.addDependency(moduleB, moduleA, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(moduleD, moduleC, DependencyScope.COMPILE, true)

    val exportedGraph = graph.getModuleDependenciesGraph()
    val moduleAEntity = moduleA.findModuleEntity()!!
    val moduleCEntity = moduleC.findModuleEntity()!!

    assertThat(exportedGraph.getModuleDependants(moduleAEntity).map { it.name }.toList())
      .describedAs("Module A should only have B from its chain")
      .containsExactlyInAnyOrder("module-b")

    assertThat(exportedGraph.getModuleDependants(moduleCEntity).map { it.name }.toList())
      .describedAs("Module C should only have D from its chain")
      .containsExactlyInAnyOrder("module-d")
  }

  @Test
  fun `complex graph with multiple paths`() {
    // A ← B (exported) ← D (exported)
    // A ← C (exported) ← D (exported)
    // B ← E (exported)
    // C ← E (exported)
    val moduleA = projectModel.createModule("module-a")
    val moduleB = projectModel.createModule("module-b")
    val moduleC = projectModel.createModule("module-c")
    val moduleD = projectModel.createModule("module-d")
    val moduleE = projectModel.createModule("module-e")

    ModuleRootModificationUtil.addDependency(moduleB, moduleA, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(moduleC, moduleA, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(moduleD, moduleB, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(moduleD, moduleC, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(moduleE, moduleB, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(moduleE, moduleC, DependencyScope.COMPILE, true)

    val exportedGraph = graph.getModuleDependenciesGraph()
    val moduleAEntity = moduleA.findModuleEntity()!!

    assertThat(exportedGraph.getModuleDependants(moduleAEntity).map { it.name }.toList())
      .describedAs("Module A should have B, C, D, and E (E reaches A via both B and C)")
      .containsExactlyInAnyOrder("module-b", "module-c", "module-d", "module-e")
  }

  @Test
  fun `different dependency scopes with exported flag`() {
    // A ← B (exported, TEST scope) ← C (exported, RUNTIME scope)
    val moduleA = projectModel.createModule("module-a")
    val moduleB = projectModel.createModule("module-b")
    val moduleC = projectModel.createModule("module-c")

    ModuleRootModificationUtil.addDependency(moduleB, moduleA, DependencyScope.TEST, true)
    ModuleRootModificationUtil.addDependency(moduleC, moduleB, DependencyScope.RUNTIME, true)

    val exportedGraph = graph.getModuleDependenciesGraph()
    val moduleAEntity = moduleA.findModuleEntity()!!

    assertThat(exportedGraph.getModuleDependants(moduleAEntity).map { it.name }.toList())
      .describedAs("Exported flag should work regardless of dependency scope")
      .containsExactlyInAnyOrder("module-b", "module-c")
  }

  @Test
  fun `circular dependency with all exported`() {
    // A ← B (exported) ← C (exported) ← A (exported)
    val moduleA = projectModel.createModule("module-a")
    val moduleB = projectModel.createModule("module-b")
    val moduleC = projectModel.createModule("module-c")

    ModuleRootModificationUtil.addDependency(moduleB, moduleA, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(moduleC, moduleB, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(moduleA, moduleC, DependencyScope.COMPILE, true)

    val exportedGraph = graph.getModuleDependenciesGraph()
    val moduleAEntity = moduleA.findModuleEntity()!!
    val moduleBEntity = moduleB.findModuleEntity()!!
    val moduleCEntity = moduleC.findModuleEntity()!!

    // In a circular dependency with all exported, each module sees all modules in the cycle (including itself)
    assertThat(exportedGraph.getModuleDependants(moduleAEntity).map { it.name }.toList())
      .describedAs("Module A should have B, C, and itself as dependents in circular chain")
      .containsExactlyInAnyOrder("module-a", "module-b", "module-c")

    assertThat(exportedGraph.getModuleDependants(moduleBEntity).map { it.name }.toList())
      .describedAs("Module B should have C, A, and itself as dependents in circular chain")
      .containsExactlyInAnyOrder("module-a", "module-b", "module-c")

    assertThat(exportedGraph.getModuleDependants(moduleCEntity).map { it.name }.toList())
      .describedAs("Module C should have A, B, and itself as dependents in circular chain")
      .containsExactlyInAnyOrder("module-a", "module-b", "module-c")
  }

  @Test
  fun `circular dependency with non-exported break`() {
    // A ← B (exported) ← C (NOT exported) ← A (exported)
    val moduleA = projectModel.createModule("module-a")
    val moduleB = projectModel.createModule("module-b")
    val moduleC = projectModel.createModule("module-c")

    ModuleRootModificationUtil.addDependency(moduleB, moduleA, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(moduleC, moduleB, DependencyScope.COMPILE, false)
    ModuleRootModificationUtil.addDependency(moduleA, moduleC, DependencyScope.COMPILE, true)

    val exportedGraph = graph.getModuleDependenciesGraph()
    val moduleBEntity = moduleB.findModuleEntity()!!

    assertThat(exportedGraph.getModuleDependants(moduleBEntity).map { it.name }.toList())
      .describedAs("Non-exported dependency breaks circular chain; C shouldn't propagate to A")
      .containsExactlyInAnyOrder("module-c")
  }

  @Test
  fun `transitive exported dependencies validation`() {
    // A ← B (exported) ← C (exported) ← D (NOT exported)
    // D is added to A's dependents because it directly depends on C
    // But D is not added to the BFS queue because D doesn't export C
    val moduleA = projectModel.createModule("module-a")
    val moduleB = projectModel.createModule("module-b")
    val moduleC = projectModel.createModule("module-c")
    val moduleD = projectModel.createModule("module-d")

    ModuleRootModificationUtil.addDependency(moduleB, moduleA, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(moduleC, moduleB, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(moduleD, moduleC, DependencyScope.COMPILE, false)

    val exportedGraph = graph.getModuleDependenciesGraph()
    val moduleAEntity = moduleA.findModuleEntity()!!
    val moduleCEntity = moduleC.findModuleEntity()!!
    val moduleBEntity = moduleB.findModuleEntity()!!

    // A's dependents: B (direct, exported), C (transitive via B), D (transitive via C, but D doesn't export C)
    assertThat(exportedGraph.getModuleDependants(moduleAEntity).map { it.name }.toList())
      .describedAs("Module A should have B, C, and D as dependents (D is included because C is in the queue)")
      .containsExactlyInAnyOrder("module-b", "module-c", "module-d")

    // B's dependents: C (direct, exported), D (transitive via C)
    assertThat(exportedGraph.getModuleDependants(moduleBEntity).map { it.name }.toList())
      .describedAs("Module B should have C and D as dependents")
      .containsExactlyInAnyOrder("module-c", "module-d")

    // C's dependents: only D (direct, not exported)
    assertThat(exportedGraph.getModuleDependants(moduleCEntity).map { it.name }.toList())
      .describedAs("Module C should only have D (no transitive propagation because D doesn't export C)")
      .containsExactlyInAnyOrder("module-d")
  }

  @Test
  fun `getIn returns direct dependents`() {
    // A ← B (NOT exported)
    // A ← C (NOT exported)
    val moduleA = projectModel.createModule("module-a")
    val moduleB = projectModel.createModule("module-b")
    val moduleC = projectModel.createModule("module-c")

    ModuleRootModificationUtil.addDependency(moduleB, moduleA, DependencyScope.COMPILE, false)
    ModuleRootModificationUtil.addDependency(moduleC, moduleA, DependencyScope.COMPILE, false)

    val exportedGraph = graph.getModuleDependenciesGraph()
    val moduleAEntity = moduleA.findModuleEntity()!!

    assertThat(exportedGraph.getModuleDependants(moduleAEntity).map { it.name }.toList())
      .describedAs("getIn() should return direct dependents even when not exported")
      .containsExactlyInAnyOrder("module-b", "module-c")
  }

  @Test
  fun `module with one exported path and one path that is not exported passes its dependants on`() {
    // base ← left (exported) ← first (NOT exported)
    // base ← right (exported) ← first (exported) ← first-top
    // The second group has the export flags the other way, so the result does not depend on the order of the search.
    // base ← left (exported) ← second (exported) ← second-top
    // base ← right (exported) ← second (NOT exported)
    val base = projectModel.createModule("base")
    val left = projectModel.createModule("left")
    val right = projectModel.createModule("right")
    val first = projectModel.createModule("first")
    val firstTop = projectModel.createModule("first-top")
    val second = projectModel.createModule("second")
    val secondTop = projectModel.createModule("second-top")

    ModuleRootModificationUtil.addDependency(left, base, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(right, base, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(first, left, DependencyScope.COMPILE, false)
    ModuleRootModificationUtil.addDependency(first, right, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(firstTop, first)
    ModuleRootModificationUtil.addDependency(second, left, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(second, right, DependencyScope.COMPILE, false)
    ModuleRootModificationUtil.addDependency(secondTop, second)

    val baseEntity = base.findModuleEntity()!!

    assertThat(graph.getModuleDependenciesGraph().getModuleDependants(baseEntity).map { it.name })
      .describedAs("Each top module gets `base` through the exported path of the module below it")
      .containsExactlyInAnyOrder("left", "right", "first", "first-top", "second", "second-top")
  }

  @Test
  fun `library dependants have the order number of the library dependency`() {
    val library = projectModel.addProjectLevelLibrary("lib")
    val user = projectModel.createModule("user")
    val other = projectModel.createModule("other")
    projectModel.createModule("unrelated")
    ModuleRootModificationUtil.addDependency(user, other)
    ModuleRootModificationUtil.addDependency(user, library)

    val libraryId = user.findModuleEntity()!!.dependencies.filterIsInstance<LibraryDependency>().single().library
    val dependants = graph.getModuleDependenciesGraph().getLibraryOrSdkDependants(libraryId)

    assertThat(dependants.keys.map { it.name }).containsExactly("user")
    val orderEntry = runReadActionBlocking { ModuleRootManager.getInstance(user).orderEntries[dependants.values.single()] }
    assertThat(orderEntry).isInstanceOf(LibraryOrderEntry::class.java)
    assertThat((orderEntry as LibraryOrderEntry).libraryName).isEqualTo("lib")
  }

  @Test
  fun `module with two dependencies on one library has the order number of the first dependency`() {
    val library = projectModel.addProjectLevelLibrary("lib")
    val user = projectModel.createModule("user")
    ModuleRootModificationUtil.updateModel(user) { model ->
      model.addLibraryEntry(library)
      model.addLibraryEntry(library)
    }

    val dependencies = user.findModuleEntity()!!.dependencies
    val libraryId = dependencies.filterIsInstance<LibraryDependency>().first().library
    assertThat(dependencies.count { it is LibraryDependency && it.library == libraryId }).isEqualTo(2)

    assertThat(graph.getModuleDependenciesGraph().getLibraryOrSdkDependants(libraryId))
      .containsExactly(entry(user.findModuleEntity()!!.symbolicId, dependencies.indexOfFirst { it is LibraryDependency }))
  }

  @Test
  fun `library without a dependency of a module has no dependants`() {
    val library = projectModel.addProjectLevelLibrary("lib")
    val user = projectModel.createModule("user")
    ModuleRootModificationUtil.addDependency(user, library)
    val libraryId = user.findModuleEntity()!!.dependencies.filterIsInstance<LibraryDependency>().single().library

    ModuleRootModificationUtil.updateModel(user) { model -> model.removeOrderEntry(model.findLibraryOrderEntry(library)!!) }

    assertThat(graph.getModuleDependenciesGraph().getLibraryOrSdkDependants(libraryId))
      .describedAs("The graph follows the change of the dependencies")
      .isEmpty()
  }

  @Test
  fun `SDK dependants are the modules with their own SDK dependency`() {
    val sdk = projectModel.addSdk("sdk")
    runWriteActionAndWait { projectModel.projectRootManager.projectSdk = sdk }
    val own = projectModel.createModule("own")
    val inheriting = projectModel.createModule("inheriting")
    ModuleRootModificationUtil.setModuleSdk(own, sdk)
    ModuleRootModificationUtil.setSdkInherited(inheriting)

    val ownDependencies = own.findModuleEntity()!!.dependencies
    val sdkId = ownDependencies.filterIsInstance<SdkDependency>().single().sdk
    assertThat(inheriting.findModuleEntity()!!.dependencies).contains(InheritedSdkDependency)

    assertThat(graph.getModuleDependenciesGraph().getLibraryOrSdkDependants(sdkId))
      .describedAs("A module that inherits the SDK of the project has no dependency on the SDK itself")
      .containsExactly(entry(own.findModuleEntity()!!.symbolicId, ownDependencies.indexOfFirst { it is SdkDependency }))
  }

  @Test
  fun `no unloaded modules returns empty`() {
    val main = projectModel.createModule("main")
    val mainEntity = main.findModuleEntity()!!

    assertThat(graph.getModuleDependenciesGraph().getModuleUnloadedDependents(mainEntity))
      .describedAs("With no unloaded modules in the project, the result must be empty")
      .isEmpty()
  }

  @Test
  fun `unloaded module directly depending on loaded module`() {
    // unloaded → main
    val unloaded = projectModel.createModule("unloaded")
    val main = projectModel.createModule("main")
    ModuleRootModificationUtil.addDependency(unloaded, main)

    projectModel.setUnloadedModules("unloaded")

    val mainEntity = main.findModuleEntity()!!
    assertThat(graph.getModuleDependenciesGraph().getModuleUnloadedDependents(mainEntity).map { it.name })
      .describedAs("Direct unloaded dependent must be returned")
      .containsExactlyInAnyOrder("unloaded")
  }

  @Test
  fun `unloaded module reached via exported transitive edge`() {
    // unloaded → main, main → common (exported)
    val unloaded = projectModel.createModule("unloaded")
    val main = projectModel.createModule("main")
    val common = projectModel.createModule("common")
    ModuleRootModificationUtil.addDependency(unloaded, main)
    ModuleRootModificationUtil.addDependency(main, common, DependencyScope.COMPILE, true)

    projectModel.setUnloadedModules("unloaded")

    val commonEntity = common.findModuleEntity()!!
    assertThat(graph.getModuleDependenciesGraph().getModuleUnloadedDependents(commonEntity).map { it.name })
      .describedAs("Unloaded module must reach `common` via main's exported edge")
      .containsExactlyInAnyOrder("unloaded")
  }

  @Test
  fun `non-exported edge blocks unloaded propagation`() {
    // unloaded → main, main → util (NOT exported)
    val unloaded = projectModel.createModule("unloaded")
    val main = projectModel.createModule("main")
    val util = projectModel.createModule("util")
    ModuleRootModificationUtil.addDependency(unloaded, main)
    ModuleRootModificationUtil.addDependency(main, util, DependencyScope.COMPILE, false)

    projectModel.setUnloadedModules("unloaded")

    val utilEntity = util.findModuleEntity()!!
    assertThat(graph.getModuleDependenciesGraph().getModuleUnloadedDependents(utilEntity))
      .describedAs("Non-exported main → util edge must NOT propagate the unloaded dependent")
      .isEmpty()
  }

  @Test
  fun `multiple unloaded modules depending on same loaded module`() {
    // unloadedA → main, unloadedB → main
    val unloadedA = projectModel.createModule("unloaded-a")
    val unloadedB = projectModel.createModule("unloaded-b")
    val main = projectModel.createModule("main")
    ModuleRootModificationUtil.addDependency(unloadedA, main)
    ModuleRootModificationUtil.addDependency(unloadedB, main)

    projectModel.setUnloadedModules("unloaded-a", "unloaded-b")

    val mainEntity = main.findModuleEntity()!!
    assertThat(graph.getModuleDependenciesGraph().getModuleUnloadedDependents(mainEntity).map { it.name })
      .describedAs("All unloaded direct dependents must be returned")
      .containsExactlyInAnyOrder("unloaded-a", "unloaded-b")
  }

  @Test
  fun `reloading clears unloaded dependents`() {
    // unloaded → main
    val unloaded = projectModel.createModule("unloaded")
    val main = projectModel.createModule("main")
    ModuleRootModificationUtil.addDependency(unloaded, main)

    projectModel.setUnloadedModules("unloaded")
    val mainEntityAfterUnload = main.findModuleEntity()!!
    assertThat(graph.getModuleDependenciesGraph().getModuleUnloadedDependents(mainEntityAfterUnload).map { it.name })
      .containsExactlyInAnyOrder("unloaded")

    projectModel.setUnloadedModules()
    val mainEntityAfterReload = main.findModuleEntity()!!
    assertThat(graph.getModuleDependenciesGraph().getModuleUnloadedDependents(mainEntityAfterReload))
      .describedAs("After reload, no unloaded dependents should remain")
      .isEmpty()
  }

  @Test
  fun `unloaded argument returns empty`() {
    // unloaded → main
    val unloaded = projectModel.createModule("unloaded")
    val main = projectModel.createModule("main")
    ModuleRootModificationUtil.addDependency(unloaded, main)

    projectModel.setUnloadedModules("unloaded")

    val unloadedEntity = (WorkspaceModel.getInstance(projectModel.project) as WorkspaceModelInternal)
      .currentSnapshotOfUnloadedEntities
      .entities(ModuleEntity::class.java)
      .first { it.name == "unloaded" }
    assertThat(graph.getModuleDependenciesGraph().getModuleUnloadedDependents(unloadedEntity))
      .describedAs("Passing an unloaded ModuleEntity is not supported")
      .isEmpty()
  }

  @Test
  fun `getModuleDependants is not polluted by unloaded modules`() {
    // unloaded → main, sibling → main (loaded, exported)
    val unloaded = projectModel.createModule("unloaded")
    val main = projectModel.createModule("main")
    val sibling = projectModel.createModule("sibling")
    ModuleRootModificationUtil.addDependency(unloaded, main)
    ModuleRootModificationUtil.addDependency(sibling, main, DependencyScope.COMPILE, true)

    projectModel.setUnloadedModules("unloaded")

    val mainEntity = main.findModuleEntity()!!
    val depsGraph = graph.getModuleDependenciesGraph()
    assertThat(depsGraph.getModuleDependants(mainEntity).map { it.name })
      .describedAs("getModuleDependants must contain only loaded modules")
      .containsExactlyInAnyOrder("sibling")
    assertThat(depsGraph.getModuleUnloadedDependents(mainEntity).map { it.name })
      .containsExactlyInAnyOrder("unloaded")
  }

  @Test
  fun `cyclic exported loaded graph with unloaded entry does not loop`() {
    // unloaded → a; a → b (exported); b → a (exported)
    val unloaded = projectModel.createModule("unloaded")
    val a = projectModel.createModule("module-a")
    val b = projectModel.createModule("module-b")
    ModuleRootModificationUtil.addDependency(unloaded, a)
    ModuleRootModificationUtil.addDependency(a, b, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(b, a, DependencyScope.COMPILE, true)

    projectModel.setUnloadedModules("unloaded")

    val aEntity = a.findModuleEntity()!!
    val bEntity = b.findModuleEntity()!!
    val depsGraph = graph.getModuleDependenciesGraph()
    assertThat(depsGraph.getModuleUnloadedDependents(aEntity).map { it.name })
      .describedAs("Query from `a`: unloaded harvested at `a` (direct dependent)")
      .containsExactlyInAnyOrder("unloaded")
    assertThat(depsGraph.getModuleUnloadedDependents(bEntity).map { it.name })
      .describedAs("Query from `b`: traverses b → a via exported edge")
      .containsExactlyInAnyOrder("unloaded")
  }
}
