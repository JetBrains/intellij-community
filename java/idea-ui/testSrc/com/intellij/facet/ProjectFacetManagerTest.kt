// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.facet

import com.intellij.facet.mock.MockFacetConfiguration
import com.intellij.facet.mock.MockFacetType
import com.intellij.facet.mock.registerFacetType
import com.intellij.openapi.Disposable
import com.intellij.testFramework.addFacet
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.removeFacet
import com.intellij.testFramework.removeModule
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class ProjectFacetManagerTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)
  private val project by projectFixture

  @BeforeEach
  fun setUp(@TestDisposable disposable: Disposable) {
    registerFacetType(MockFacetType(), disposable)
  }

  @Test
  fun testHasFacets() {
    val manager = ProjectFacetManager.getInstance(project)
    assertThat(manager.hasFacets(MockFacetType.ID)).isFalse
    val facet = project.createModule().addFacet(MockFacetType.getInstance(), MockFacetConfiguration())
    assertThat(manager.hasFacets(MockFacetType.ID)).isTrue
    removeFacet(facet)
    assertThat(manager.hasFacets(MockFacetType.ID)).isFalse
  }

  @Test
  fun testRemoveModuleWithFacet() {
    val module = project.createModule()
    project.createModule().addFacet(MockFacetType.getInstance(), MockFacetConfiguration())
    val manager = ProjectFacetManager.getInstance(project)
    assertThat(manager.hasFacets(MockFacetType.ID)).isTrue
    project.removeModule(module)
    assertThat(manager.hasFacets(MockFacetType.ID)).isFalse
  }
}