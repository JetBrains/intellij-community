// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.facet

import com.intellij.facet.mock.MockFacet
import com.intellij.facet.mock.MockFacetConfiguration
import com.intellij.facet.mock.MockFacetType
import com.intellij.facet.mock.MockSubFacetType
import com.intellij.facet.mock.registerFacetType
import com.intellij.ide.highlighter.ModuleFileType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.module.EmptyModuleType
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectModelExternalSource
import com.intellij.openapi.util.Disposer
import com.intellij.project.stateStore
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly

/**
 * The facets of one module for a facet test.
 *
 * For each test, the fixture registers [MockFacetType] and [MockSubFacetType]. After the test, it removes all the facets of the project,
 * disposes the modules that the test created, and unregisters the facet types.
 * The helpers commit each facet model in a write action, and then check the consistency of the facet manager.
 *
 * Create it with [facetTestFixture].
 */
@TestOnly
class FacetTestFixture private constructor(val module: Module) {
  val project: Project
    get() = module.project

  val facetManager: FacetManager
    get() = FacetManager.getInstance(module)

  fun commit(model: ModifiableFacetModel) {
    WriteAction.runAndWait<RuntimeException> { model.commit() }
    (facetManager as FacetManagerBase).checkConsistency()
  }

  @JvmOverloads
  fun createFacet(name: String = "facet"): MockFacet = MockFacet(module, name)

  fun createSubFacet(parent: MockFacet, name: String): Facet<MockFacetConfiguration> {
    return Facet(MockSubFacetType.getInstance(), module, name, MockFacetConfiguration(), parent)
  }

  fun removeFacet(facet: Facet<*>) {
    val model = facetManager.createModifiableModel()
    model.removeFacet(facet)
    commit(model)
  }

  fun addFacet(): MockFacet = addFacet("name")

  fun addFacet(name: String): MockFacet = addFacet(createFacet(name))

  @JvmOverloads
  fun addFacet(facet: MockFacet, externalSource: ProjectModelExternalSource? = null): MockFacet {
    val model = facetManager.createModifiableModel()
    model.addFacet(facet, externalSource)
    commit(model)
    return facet
  }

  @JvmOverloads
  fun addSubFacet(parent: MockFacet, name: String, externalSource: ProjectModelExternalSource? = null): Facet<MockFacetConfiguration> {
    val model = facetManager.createModifiableModel()
    val facet = createSubFacet(parent, name)
    model.addFacet(facet, externalSource)
    commit(model)
    return facet
  }

  fun renameFacet(facet: Facet<*>, newName: String) {
    val model = facetManager.createModifiableModel()
    model.rename(facet, newName)
    commit(model)
  }

  private fun removeAllFacets() {
    for (module in ModuleManager.getInstance(project).modules) {
      val manager = FacetManager.getInstance(module)
      val model = manager.createModifiableModel()
      for (facet in manager.allFacets) {
        model.removeFacet(facet)
      }
      commit(model)
    }
  }

  private fun disposeOtherModules(modulesBefore: Set<Module>) {
    WriteAction.runAndWait<RuntimeException> {
      val moduleManager = ModuleManager.getInstance(project)
      for (module in moduleManager.modules) {
        if (module !in modulesBefore) {
          moduleManager.disposeModule(module)
        }
      }
    }
  }

  companion object {
    /**
     * Creates a module [moduleName] of the empty module type in the directory of [project], as `createModule` of `HeavyPlatformTestCase`.
     * The test disposes it. [facetTestFixture] disposes it after the test.
     */
    @JvmStatic
    fun createEmptyModule(project: Project, moduleName: String): Module {
      val moduleFile = project.stateStore.projectBasePath.resolve(moduleName + ModuleFileType.DOT_DEFAULT_EXTENSION)
      return WriteAction.computeAndWait<Module, RuntimeException> {
        ModuleManager.getInstance(project).newModule(moduleFile, EmptyModuleType.EMPTY_MODULE)
      }
    }

    /**
     * Creates an opened project with one module of the empty module type, as `HeavyPlatformTestCase` creates it.
     * Declare it in a static field to share the project in a class, or in an instance field to get a new project for each test.
     */
    @JvmStatic
    fun facetModuleFixture(): TestFixture<Module> = testFixture("facetModuleFixture") {
      val projectFixture = projectFixture(openAfterCreation = true)
      projectFixture.init()
      val module = projectFixture.moduleFixture(tempPathFixture(), moduleTypeId = EmptyModuleType.EMPTY_MODULE).init()
      initialized(module) {}
    }

    /**
     * Creates a [FacetTestFixture] on the module of [moduleFixture] for each test. Declare it as an instance field.
     */
    @JvmStatic
    fun facetTestFixture(moduleFixture: TestFixture<Module>): TestFixture<FacetTestFixture> = testFixture("facetTestFixture") {
      val module = moduleFixture.init()
      val facetTypesDisposable: Disposable = Disposer.newDisposable("facetTestFixture")
      registerFacetType(MockFacetType(), facetTypesDisposable)
      registerFacetType(MockSubFacetType(), facetTypesDisposable)
      val modulesBefore = ModuleManager.getInstance(module.project).modules.toSet()
      val fixture = FacetTestFixture(module)
      initialized(fixture) {
        try {
          try {
            fixture.removeAllFacets()
          }
          finally {
            fixture.disposeOtherModules(modulesBefore)
          }
        }
        finally {
          Disposer.dispose(facetTypesDisposable)
        }
      }
    }
  }
}
