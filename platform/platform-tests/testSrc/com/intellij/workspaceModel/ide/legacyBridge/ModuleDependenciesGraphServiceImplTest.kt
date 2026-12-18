// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide.legacyBridge

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.DependencyScope
import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.impl.WorkspaceModelInternal
import com.intellij.platform.workspace.jps.entities.DependencyScope as EntityDependencyScope
import com.intellij.platform.workspace.jps.entities.InheritedSdkDependency
import com.intellij.platform.workspace.jps.entities.LibraryDependency
import com.intellij.platform.workspace.jps.entities.ModuleDependency
import com.intellij.platform.workspace.jps.entities.ModuleDependencyItem
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.ModuleSourceDependency
import com.intellij.platform.workspace.jps.entities.SdkDependency
import com.intellij.projectModel.ModuleDependenciesGraphService
import com.intellij.testFramework.addProjectLevelLibrary
import com.intellij.testFramework.addSdk
import com.intellij.testFramework.addSourceRoot
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualDirectory
import com.intellij.testFramework.newVirtualFile
import com.intellij.testFramework.setUnloadedModules
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.entry
import org.jetbrains.jps.model.java.JavaSourceRootType
import org.junit.jupiter.api.Test

@TestApplication
class ModuleDependenciesGraphServiceImplTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)
  private val disposableFixture = disposableFixture()

  private val graph: ModuleDependenciesGraphService
    get() = ModuleDependenciesGraphService.getInstance(projectFixture.get())

  @Test
  fun `single module with no dependencies`() {
    val moduleA = projectFixture.get().createModule("module-a").findModuleEntity()!!

    val exportedGraph = graph.getModuleDependenciesGraph()

    assertThat(exportedGraph.getModuleDependants(moduleA).toList())
      .describedAs("Module with no dependencies should have no incoming edges")
      .isEmpty()
  }

  @Test
  fun `linear chain with all exported dependencies`() {
    // A ← B (exported) ← C (exported)
    val moduleA = projectFixture.get().createModule("module-a")
    val moduleB = projectFixture.get().createModule("module-b")
    val moduleC = projectFixture.get().createModule("module-c")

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
    val moduleA = projectFixture.get().createModule("module-a")
    val moduleB = projectFixture.get().createModule("module-b")
    val moduleC = projectFixture.get().createModule("module-c")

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
    val moduleA = projectFixture.get().createModule("module-a")
    val moduleB = projectFixture.get().createModule("module-b")
    val moduleC = projectFixture.get().createModule("module-c")
    val moduleD = projectFixture.get().createModule("module-d")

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
    val moduleA = projectFixture.get().createModule("module-a")
    val moduleB = projectFixture.get().createModule("module-b")
    val moduleC = projectFixture.get().createModule("module-c")
    val moduleD = projectFixture.get().createModule("module-d")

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
    val moduleA = projectFixture.get().createModule("module-a")
    val moduleB = projectFixture.get().createModule("module-b")
    val moduleC = projectFixture.get().createModule("module-c")
    val moduleD = projectFixture.get().createModule("module-d")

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
    val moduleA = projectFixture.get().createModule("module-a")
    val moduleB = projectFixture.get().createModule("module-b")
    val moduleC = projectFixture.get().createModule("module-c")
    val moduleD = projectFixture.get().createModule("module-d")
    val moduleE = projectFixture.get().createModule("module-e")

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
    val moduleA = projectFixture.get().createModule("module-a")
    val moduleB = projectFixture.get().createModule("module-b")
    val moduleC = projectFixture.get().createModule("module-c")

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
    val moduleA = projectFixture.get().createModule("module-a")
    val moduleB = projectFixture.get().createModule("module-b")
    val moduleC = projectFixture.get().createModule("module-c")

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
    val moduleA = projectFixture.get().createModule("module-a")
    val moduleB = projectFixture.get().createModule("module-b")
    val moduleC = projectFixture.get().createModule("module-c")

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
    val moduleA = projectFixture.get().createModule("module-a")
    val moduleB = projectFixture.get().createModule("module-b")
    val moduleC = projectFixture.get().createModule("module-c")
    val moduleD = projectFixture.get().createModule("module-d")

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
    val moduleA = projectFixture.get().createModule("module-a")
    val moduleB = projectFixture.get().createModule("module-b")
    val moduleC = projectFixture.get().createModule("module-c")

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
    val base = projectFixture.get().createModule("base")
    val left = projectFixture.get().createModule("left")
    val right = projectFixture.get().createModule("right")
    val first = projectFixture.get().createModule("first")
    val firstTop = projectFixture.get().createModule("first-top")
    val second = projectFixture.get().createModule("second")
    val secondTop = projectFixture.get().createModule("second-top")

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
    val library = projectFixture.get().addProjectLevelLibrary("lib")
    val user = projectFixture.get().createModule("user")
    val other = projectFixture.get().createModule("other")
    projectFixture.get().createModule("unrelated")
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
    val library = projectFixture.get().addProjectLevelLibrary("lib")
    val user = projectFixture.get().createModule("user")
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
    val library = projectFixture.get().addProjectLevelLibrary("lib")
    val user = projectFixture.get().createModule("user")
    ModuleRootModificationUtil.addDependency(user, library)
    val libraryId = user.findModuleEntity()!!.dependencies.filterIsInstance<LibraryDependency>().single().library

    ModuleRootModificationUtil.updateModel(user) { model -> model.removeOrderEntry(model.findLibraryOrderEntry(library)!!) }

    assertThat(graph.getModuleDependenciesGraph().getLibraryOrSdkDependants(libraryId))
      .describedAs("The graph follows the change of the dependencies")
      .isEmpty()
  }

  @Test
  fun `SDK dependants are the modules with their own SDK dependency`() {
    val sdk = projectFixture.get().addSdk("sdk", disposableFixture.get())
    runWriteActionAndWait { ProjectRootManager.getInstance(projectFixture.get()).projectSdk = sdk }
    val own = projectFixture.get().createModule("own")
    val inheriting = projectFixture.get().createModule("inheriting")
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
  fun `all library dependants have the dependants of a module that exports the library`() {
    // lib ← exporter (exported) ← user ; lib ← keeper (NOT exported) ← keeper-user
    val library = projectFixture.get().addProjectLevelLibrary("lib")
    val exporter = projectFixture.get().createModule("exporter")
    val user = projectFixture.get().createModule("user")
    val keeper = projectFixture.get().createModule("keeper")
    val keeperUser = projectFixture.get().createModule("keeper-user")
    projectFixture.get().createModule("unrelated")
    ModuleRootModificationUtil.addDependency(exporter, library, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(user, exporter)
    ModuleRootModificationUtil.addDependency(keeper, library, DependencyScope.COMPILE, false)
    ModuleRootModificationUtil.addDependency(keeperUser, keeper)

    val libraryId = exporter.findModuleEntity()!!.dependencies.filterIsInstance<LibraryDependency>().single().library

    assertThat(graph.getModuleDependenciesGraph().getAllLibraryOrSdkDependants(libraryId).map { it.name })
      .describedAs("`keeper-user` does not get the library, because `keeper` does not export it")
      .containsExactlyInAnyOrder("exporter", "user", "keeper")
  }

  @Test
  fun `library exporters share a dependant that also uses the library directly`() {
    val library = projectFixture.get().addProjectLevelLibrary("lib")
    val left = projectFixture.get().createModule("left")
    val right = projectFixture.get().createModule("right")
    val shared = projectFixture.get().createModule("shared")
    val user = projectFixture.get().createModule("user")
    ModuleRootModificationUtil.addDependency(left, library, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(right, library, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(shared, library, DependencyScope.COMPILE, false)
    ModuleRootModificationUtil.addDependency(shared, left, DependencyScope.COMPILE, false)
    ModuleRootModificationUtil.addDependency(shared, right, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(user, shared)

    val libraryId = left.findModuleEntity()!!.dependencies.filterIsInstance<LibraryDependency>().single().library
    assertThat(graph.getModuleDependenciesGraph().getAllLibraryOrSdkDependants(libraryId).map { it.name })
      .containsExactlyInAnyOrder("left", "right", "shared", "user")
  }

  @Test
  fun `all SDK dependants have the modules that inherit the project SDK`() {
    val projectSdk = projectFixture.get().addSdk("project-sdk", disposableFixture.get())
    val otherSdk = projectFixture.get().addSdk("other-sdk", disposableFixture.get())
    runWriteActionAndWait { ProjectRootManager.getInstance(projectFixture.get()).projectSdk = projectSdk }
    val own = projectFixture.get().createModule("own")
    val inheriting = projectFixture.get().createModule("inheriting")
    val other = projectFixture.get().createModule("other")
    ModuleRootModificationUtil.setModuleSdk(own, projectSdk)
    ModuleRootModificationUtil.setSdkInherited(inheriting)
    ModuleRootModificationUtil.setModuleSdk(other, otherSdk)

    val projectSdkId = own.findModuleEntity()!!.dependencies.filterIsInstance<SdkDependency>().single().sdk
    val otherSdkId = other.findModuleEntity()!!.dependencies.filterIsInstance<SdkDependency>().single().sdk
    val depsGraph = graph.getModuleDependenciesGraph()

    assertThat(depsGraph.getAllLibraryOrSdkDependants(projectSdkId).map { it.name }).containsExactlyInAnyOrder("own", "inheriting")
    assertThat(depsGraph.getAllLibraryOrSdkDependants(otherSdkId).map { it.name }).containsExactlyInAnyOrder("other")
  }

  @Test
  fun `dependant modules of a library file are the modules that get the library`() {
    val classesRoot = projectDirFixture.get().newVirtualDirectory("lib-classes")
    val library = projectFixture.get().addProjectLevelLibrary("lib") { it.addRoot(classesRoot, OrderRootType.CLASSES) }
    val exporter = projectFixture.get().createModule("b-exporter")
    val user = projectFixture.get().createModule("a-user")
    projectFixture.get().createModule("unrelated")
    ModuleRootModificationUtil.addDependency(exporter, library, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(user, exporter)

    val dependants = runReadActionBlocking { graph.getDependantModules(classesRoot) }

    assertThat(dependants.map { it.name }).describedAs("The result is in the order of the module names").containsExactly("a-user", "b-exporter")
  }

  @Test
  fun `dependant modules of a source file are its module and the dependants of the module`() {
    val owner = projectFixture.get().createModule("owner")
    val user = projectFixture.get().createModule("user")
    projectFixture.get().createModule("unrelated")
    ModuleRootModificationUtil.addDependency(user, owner)
    val sourceRoot = owner.addSourceRoot("src", JavaSourceRootType.SOURCE)
    val contentFile = projectDirFixture.get().newVirtualFile("outside/file.txt")

    val dependants = runReadActionBlocking { graph.getDependantModules(sourceRoot) }
    val dependantsOfOtherFile = runReadActionBlocking { graph.getDependantModules(contentFile) }

    assertThat(dependants.map { it.name }).containsExactly("owner", "user")
    assertThat(dependantsOfOtherFile).describedAs("A file outside the source roots and the libraries has no dependants").isEmpty()
  }

  @Test
  fun `dependencies with a library file are the library dependency and the dependency on a module that exports the library`() {
    val classesRoot = projectDirFixture.get().newVirtualDirectory("lib-classes")
    val library = projectFixture.get().addProjectLevelLibrary("lib") { it.addRoot(classesRoot, OrderRootType.CLASSES) }
    val exporter = projectFixture.get().createModule("exporter")
    val user = projectFixture.get().createModule("user")
    val keeper = projectFixture.get().createModule("keeper")
    val keeperUser = projectFixture.get().createModule("keeper-user")
    ModuleRootModificationUtil.addDependency(exporter, library, DependencyScope.TEST, true)
    ModuleRootModificationUtil.addDependency(user, exporter, DependencyScope.RUNTIME, false)
    ModuleRootModificationUtil.addDependency(keeper, library, DependencyScope.COMPILE, false)
    ModuleRootModificationUtil.addDependency(keeperUser, keeper)

    val libraryId = exporter.findModuleEntity()!!.dependencies.filterIsInstance<LibraryDependency>().single().library

    assertThat(dependenciesWithFile(exporter, classesRoot)).containsExactly(LibraryDependency(libraryId, true, EntityDependencyScope.TEST))
    assertThat(dependenciesWithFile(user, classesRoot))
      .containsExactly(ModuleDependency(exporter.findModuleEntity()!!.symbolicId, false, EntityDependencyScope.RUNTIME, false))
    assertThat(dependenciesWithFile(keeper, classesRoot)).containsExactly(LibraryDependency(libraryId, false, EntityDependencyScope.COMPILE))
    assertThat(dependenciesWithFile(keeperUser, classesRoot)).describedAs("`keeper` does not export the library").isEmpty()
  }

  @Test
  fun `both dependencies in an export cycle give the library to the user`() {
    val root = projectDirFixture.get().newVirtualDirectory("lib-classes")
    val library = projectFixture.get().addProjectLevelLibrary("lib") { it.addRoot(root, OrderRootType.CLASSES) }
    val a = projectFixture.get().createModule("a")
    val b = projectFixture.get().createModule("b")
    val user = projectFixture.get().createModule("user")
    ModuleRootModificationUtil.addDependency(a, b, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(b, a, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(a, library, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(user, a, DependencyScope.COMPILE, false)
    ModuleRootModificationUtil.addDependency(user, b, DependencyScope.TEST, false)

    assertThat(dependenciesWithFile(user, root)).containsExactly(
      ModuleDependency(a.findModuleEntity()!!.symbolicId, false, EntityDependencyScope.COMPILE, false),
      ModuleDependency(b.findModuleEntity()!!.symbolicId, false, EntityDependencyScope.TEST, false),
    )
  }

  @Test
  fun `dependencies with a source file are the module source and the dependency on a module that gives the file`() {
    val owner = projectFixture.get().createModule("owner")
    val exporter = projectFixture.get().createModule("exporter")
    val user = projectFixture.get().createModule("user")
    val keeper = projectFixture.get().createModule("keeper")
    val keeperUser = projectFixture.get().createModule("keeper-user")
    val sourceRoot = owner.addSourceRoot("src", JavaSourceRootType.SOURCE)
    ModuleRootModificationUtil.addDependency(exporter, owner, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(user, exporter)
    ModuleRootModificationUtil.addDependency(keeper, owner, DependencyScope.COMPILE, false)
    ModuleRootModificationUtil.addDependency(keeperUser, keeper)

    assertThat(dependenciesWithFile(owner, sourceRoot)).containsExactly(ModuleSourceDependency)
    assertThat(dependenciesWithFile(exporter, sourceRoot).filterIsInstance<ModuleDependency>().map { it.module.name }).containsExactly("owner")
    assertThat(dependenciesWithFile(user, sourceRoot).filterIsInstance<ModuleDependency>().map { it.module.name }).containsExactly("exporter")
    assertThat(dependenciesWithFile(keeper, sourceRoot).filterIsInstance<ModuleDependency>().map { it.module.name }).containsExactly("owner")
    assertThat(dependenciesWithFile(keeperUser, sourceRoot)).describedAs("`keeper` does not export `owner`").isEmpty()
  }

  @Test
  fun `dependencies with an SDK file are the SDK dependency and the inherited SDK dependency`() {
    val classesRoot = projectDirFixture.get().newVirtualDirectory("sdk-classes")
    val projectSdk = projectFixture.get().addSdk("project-sdk", disposableFixture.get()) { it.addRoot(classesRoot, OrderRootType.CLASSES) }
    val otherSdk = projectFixture.get().addSdk("other-sdk", disposableFixture.get())
    runWriteActionAndWait { ProjectRootManager.getInstance(projectFixture.get()).projectSdk = projectSdk }
    val own = projectFixture.get().createModule("own")
    val inheriting = projectFixture.get().createModule("inheriting")
    val other = projectFixture.get().createModule("other")
    ModuleRootModificationUtil.setModuleSdk(own, projectSdk)
    ModuleRootModificationUtil.setSdkInherited(inheriting)
    ModuleRootModificationUtil.setModuleSdk(other, otherSdk)

    assertThat(dependenciesWithFile(own, classesRoot)).hasSize(1).allMatch { it is SdkDependency }
    assertThat(dependenciesWithFile(inheriting, classesRoot)).containsExactly(InheritedSdkDependency)
    assertThat(dependenciesWithFile(other, classesRoot)).isEmpty()
  }

  @Test
  fun `dependencies with a file are the order entries that the file index gives`() {
    // a → b (exported), lib1 (TEST); b → c (exported, TEST), lib2 (exported); c → lib1 (exported), a (exported)
    // d → a (NOT exported), lib2; e → d (exported)
    val lib1Root = projectDirFixture.get().newVirtualDirectory("lib1-classes")
    val lib2Root = projectDirFixture.get().newVirtualDirectory("lib2-classes")
    val sdkRoot = projectDirFixture.get().newVirtualDirectory("sdk-classes")
    val lib1 = projectFixture.get().addProjectLevelLibrary("lib1") { it.addRoot(lib1Root, OrderRootType.CLASSES) }
    val lib2 = projectFixture.get().addProjectLevelLibrary("lib2") { it.addRoot(lib2Root, OrderRootType.CLASSES) }
    val sdk = projectFixture.get().addSdk("sdk", disposableFixture.get()) { it.addRoot(sdkRoot, OrderRootType.CLASSES) }
    runWriteActionAndWait { ProjectRootManager.getInstance(projectFixture.get()).projectSdk = sdk }
    val modules = listOf("a", "b", "c", "d", "e").associateWith { projectFixture.get().createModule(it) }
    val (a, b, c, d, e) = modules.values.toList()
    val files = modules.values.map { it.addSourceRoot("src", JavaSourceRootType.SOURCE) } + listOf(lib1Root, lib2Root, sdkRoot)
    ModuleRootModificationUtil.setModuleSdk(a, sdk)
    listOf(b, c, d, e).forEach { ModuleRootModificationUtil.setSdkInherited(it) }
    ModuleRootModificationUtil.addDependency(a, b, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(a, lib1, DependencyScope.TEST, false)
    ModuleRootModificationUtil.addDependency(b, c, DependencyScope.TEST, true)
    ModuleRootModificationUtil.addDependency(b, lib2, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(c, lib1, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(c, a, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(d, a, DependencyScope.COMPILE, false)
    ModuleRootModificationUtil.addDependency(d, lib2, DependencyScope.PROVIDED, false)
    ModuleRootModificationUtil.addDependency(e, d, DependencyScope.COMPILE, true)

    assertSameAsFileIndex(modules.values, files)
  }

  /**
   * Checks [ModuleDependenciesGraphService.getDependenciesWithFile] and [ModuleDependenciesGraphService.getDependantModules]
   * against the order entries that the file index gives.
   */
  private fun assertSameAsFileIndex(modules: Collection<Module>, files: Collection<VirtualFile>) {
    for (file in files) {
      val owners = HashSet<String>()
      for (module in modules) {
        val (expected, actual) = runReadActionBlocking {
          val rootManager = ModuleRootManager.getInstance(module)
          val fileEntries = rootManager.fileIndex.getOrderEntriesForFile(file).toSet()
          val dependenciesWithFile = graph.getDependenciesWithFile(module, file)
          val dependencies = module.findModuleEntity()!!.dependencies
          Pair(rootManager.orderEntries.indices.filter { rootManager.orderEntries[it] in fileEntries },
               dependencies.indices.filter { dependencies[it] in dependenciesWithFile })
        }
        assertThat(actual).describedAs("Dependencies of '${module.name}' with ${file.path}").isEqualTo(expected)
        if (expected.isNotEmpty()) owners.add(module.name)
      }
      assertThat(runReadActionBlocking { graph.getDependantModules(file) }.map { it.name })
        .describedAs("Dependant modules of ${file.path}")
        .containsExactlyElementsOf(owners.sorted())
    }
  }

  private fun dependenciesWithFile(module: Module, file: VirtualFile): List<ModuleDependencyItem> {
    return runReadActionBlocking { graph.getDependenciesWithFile(module, file) }
  }

  @Test
  fun `no unloaded modules returns empty`() {
    val main = projectFixture.get().createModule("main")
    val mainEntity = main.findModuleEntity()!!

    assertThat(graph.getModuleDependenciesGraph().getModuleUnloadedDependents(mainEntity))
      .describedAs("With no unloaded modules in the project, the result must be empty")
      .isEmpty()
  }

  @Test
  fun `unloaded module directly depending on loaded module`() {
    // unloaded → main
    val unloaded = projectFixture.get().createModule("unloaded")
    val main = projectFixture.get().createModule("main")
    ModuleRootModificationUtil.addDependency(unloaded, main)

    projectFixture.get().setUnloadedModules("unloaded")

    val mainEntity = main.findModuleEntity()!!
    assertThat(graph.getModuleDependenciesGraph().getModuleUnloadedDependents(mainEntity).map { it.name })
      .describedAs("Direct unloaded dependent must be returned")
      .containsExactlyInAnyOrder("unloaded")
  }

  @Test
  fun `unloaded module reached via exported transitive edge`() {
    // unloaded → main, main → common (exported)
    val unloaded = projectFixture.get().createModule("unloaded")
    val main = projectFixture.get().createModule("main")
    val common = projectFixture.get().createModule("common")
    ModuleRootModificationUtil.addDependency(unloaded, main)
    ModuleRootModificationUtil.addDependency(main, common, DependencyScope.COMPILE, true)

    projectFixture.get().setUnloadedModules("unloaded")

    val commonEntity = common.findModuleEntity()!!
    assertThat(graph.getModuleDependenciesGraph().getModuleUnloadedDependents(commonEntity).map { it.name })
      .describedAs("Unloaded module must reach `common` via main's exported edge")
      .containsExactlyInAnyOrder("unloaded")
  }

  @Test
  fun `non-exported edge blocks unloaded propagation`() {
    // unloaded → main, main → util (NOT exported)
    val unloaded = projectFixture.get().createModule("unloaded")
    val main = projectFixture.get().createModule("main")
    val util = projectFixture.get().createModule("util")
    ModuleRootModificationUtil.addDependency(unloaded, main)
    ModuleRootModificationUtil.addDependency(main, util, DependencyScope.COMPILE, false)

    projectFixture.get().setUnloadedModules("unloaded")

    val utilEntity = util.findModuleEntity()!!
    assertThat(graph.getModuleDependenciesGraph().getModuleUnloadedDependents(utilEntity))
      .describedAs("Non-exported main → util edge must NOT propagate the unloaded dependent")
      .isEmpty()
  }

  @Test
  fun `multiple unloaded modules depending on same loaded module`() {
    // unloadedA → main, unloadedB → main
    val unloadedA = projectFixture.get().createModule("unloaded-a")
    val unloadedB = projectFixture.get().createModule("unloaded-b")
    val main = projectFixture.get().createModule("main")
    ModuleRootModificationUtil.addDependency(unloadedA, main)
    ModuleRootModificationUtil.addDependency(unloadedB, main)

    projectFixture.get().setUnloadedModules("unloaded-a", "unloaded-b")

    val mainEntity = main.findModuleEntity()!!
    assertThat(graph.getModuleDependenciesGraph().getModuleUnloadedDependents(mainEntity).map { it.name })
      .describedAs("All unloaded direct dependents must be returned")
      .containsExactlyInAnyOrder("unloaded-a", "unloaded-b")
  }

  @Test
  fun `reloading clears unloaded dependents`() {
    // unloaded → main
    val unloaded = projectFixture.get().createModule("unloaded")
    val main = projectFixture.get().createModule("main")
    ModuleRootModificationUtil.addDependency(unloaded, main)

    projectFixture.get().setUnloadedModules("unloaded")
    val mainEntityAfterUnload = main.findModuleEntity()!!
    assertThat(graph.getModuleDependenciesGraph().getModuleUnloadedDependents(mainEntityAfterUnload).map { it.name })
      .containsExactlyInAnyOrder("unloaded")

    projectFixture.get().setUnloadedModules()
    val mainEntityAfterReload = main.findModuleEntity()!!
    assertThat(graph.getModuleDependenciesGraph().getModuleUnloadedDependents(mainEntityAfterReload))
      .describedAs("After reload, no unloaded dependents should remain")
      .isEmpty()
  }

  @Test
  fun `unloaded argument returns empty`() {
    // unloaded → main
    val unloaded = projectFixture.get().createModule("unloaded")
    val main = projectFixture.get().createModule("main")
    ModuleRootModificationUtil.addDependency(unloaded, main)

    projectFixture.get().setUnloadedModules("unloaded")

    val unloadedEntity = (WorkspaceModel.getInstance(projectFixture.get()) as WorkspaceModelInternal)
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
    val unloaded = projectFixture.get().createModule("unloaded")
    val main = projectFixture.get().createModule("main")
    val sibling = projectFixture.get().createModule("sibling")
    ModuleRootModificationUtil.addDependency(unloaded, main)
    ModuleRootModificationUtil.addDependency(sibling, main, DependencyScope.COMPILE, true)

    projectFixture.get().setUnloadedModules("unloaded")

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
    val unloaded = projectFixture.get().createModule("unloaded")
    val a = projectFixture.get().createModule("module-a")
    val b = projectFixture.get().createModule("module-b")
    ModuleRootModificationUtil.addDependency(unloaded, a)
    ModuleRootModificationUtil.addDependency(a, b, DependencyScope.COMPILE, true)
    ModuleRootModificationUtil.addDependency(b, a, DependencyScope.COMPILE, true)

    projectFixture.get().setUnloadedModules("unloaded")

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
