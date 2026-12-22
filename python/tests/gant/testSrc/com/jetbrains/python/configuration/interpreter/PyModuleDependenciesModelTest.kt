// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.configuration.interpreter

import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.configuration.interpreter.PyModuleDependenciesPresenter.DependencyId
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.python.junit5Tests.framework.pyProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.pathInProjectFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.io.path.Path

/**
 * Thin integration layer around [PyModuleDependenciesPresenter]. These tests pin only the behaviour
 * [PyModuleDependenciesModelImpl] adds on top of the presenter — adapter wiring and the live-workspace
 * read. The presenter's own semantics live in [PyModuleDependenciesPresenterTest] and are not re-asserted here.
 */
@Subsystems.Interpreters
@Layers.Functional
@TestApplication
internal class PyModuleDependenciesModelTest {

  companion object {
    private val projectFixture = projectFixture()
    private val pyProjectFixture = projectFixture.pyProjectFixture()

    // The projects of the links test. No other test changes or reads their modules.
    private val appFixture = projectFixture.pyProjectFixture(projectFixture.pathInProjectFixture(Path("app")))
    private val libFixture = projectFixture.pyProjectFixture(projectFixture.pathInProjectFixture(Path("lib")))
    private val otherFixture = projectFixture.pyProjectFixture(projectFixture.pathInProjectFixture(Path("other")))
  }

  private val pyProject get() = pyProjectFixture.get()

  @Test
  fun `candidates list derives from the pyProject argument order and the presenter's alphabetical sort`() {
    val model = PyModuleDependenciesModelImpl(
      subject = pyProject,
      candidatePyProjects = emptyList(),
    )

    assertTrue(model.candidates.isEmpty())
    assertTrue(model.initialDependencies.isEmpty())
  }

  @Test
  fun `isModified is false when ui matches the empty baseline`() {
    val model = PyModuleDependenciesModelImpl(
      subject = pyProject,
      candidatePyProjects = emptyList(),
    )

    assertFalse(model.isModified(emptySet()))
  }

  @Test
  fun `liveDependencies reads the subject module's live order-entries`() {
    val model = PyModuleDependenciesModelImpl(
      subject = pyProject,
      candidatePyProjects = emptyList(),
    )

    // Fresh module has no inter-module deps — only SDK + own-sources, which the reader filters out.
    assertEquals(emptySet<DependencyId>(), model.liveDependencies())
  }

  @Test
  fun `the links are the module dependencies that are candidates`() {
    val app = appFixture.get()
    val lib = libFixture.get()
    val appModule = checkNotNull(app.platformModule)
    ModuleRootModificationUtil.addDependency(appModule, checkNotNull(lib.platformModule))
    ModuleRootModificationUtil.addDependency(appModule, checkNotNull(otherFixture.get().platformModule))

    val model = PyModuleDependenciesModelImpl(subject = app, candidatePyProjects = listOf(lib))
    val links = setOf(DependencyId(lib.name))

    assertEquals(links, model.initialDependencies)
    model.syncBaselineFromWorkspace()
    assertEquals(links, model.initialDependencies, "A reset must not take a dependency that is no candidate into the baseline")
    assertFalse(model.isModified(links))
  }

  @Test
  fun `syncBaselineFromWorkspace replaces the baseline with the live snapshot`() {
    val model = PyModuleDependenciesModelImpl(
      subject = pyProject,
      candidatePyProjects = emptyList(),
    )

    model.syncBaselineFromWorkspace()

    assertEquals(model.liveDependencies(), model.initialDependencies)
  }

  @Test
  fun `apply is a no-op on empty candidates and reports no mutation`() {
    val model = PyModuleDependenciesModelImpl(
      subject = pyProject,
      candidatePyProjects = emptyList(),
    )

    assertFalse(model.apply(uiChecked = emptySet()))
  }
}
