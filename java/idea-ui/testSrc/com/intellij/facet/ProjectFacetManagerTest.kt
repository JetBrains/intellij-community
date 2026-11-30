// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.facet

import com.intellij.facet.mock.MockFacetConfiguration
import com.intellij.facet.mock.MockFacetType
import com.intellij.facet.mock.registerFacetType
import com.intellij.openapi.Disposable
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.rules.ProjectModelExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

@TestApplication
class ProjectFacetManagerTest {
  @RegisterExtension
  private val projectModel = ProjectModelExtension()

  @BeforeEach
  fun setUp(@TestDisposable disposable: Disposable) {
    registerFacetType(MockFacetType(), disposable)
  }

  @Test
  fun testHasFacets() {
    val manager = ProjectFacetManager.getInstance(projectModel.project)
    assertThat(manager.hasFacets(MockFacetType.ID)).isFalse
    val facet = projectModel.addFacet(projectModel.createModule(), MockFacetType.getInstance(), MockFacetConfiguration())
    assertThat(manager.hasFacets(MockFacetType.ID)).isTrue
    projectModel.removeFacet(facet)
    assertThat(manager.hasFacets(MockFacetType.ID)).isFalse
  }

  @Test
  fun testRemoveModuleWithFacet() {
    val module = projectModel.createModule()
    projectModel.addFacet(projectModel.createModule(), MockFacetType.getInstance(), MockFacetConfiguration())
    val manager = ProjectFacetManager.getInstance(projectModel.project)
    assertThat(manager.hasFacets(MockFacetType.ID)).isTrue
    projectModel.removeModule(module)
    assertThat(manager.hasFacets(MockFacetType.ID)).isFalse
  }
}