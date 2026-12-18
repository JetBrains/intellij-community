// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.roots

import com.intellij.openapi.module.ModuleManager
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
class ModuleGraphTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)

  @Test
  fun `module graph`() {
    val a = projectFixture.get().createModule("a")
    val b = projectFixture.get().createModule("b")
    val c = projectFixture.get().createModule("c")
    ModuleRootModificationUtil.addDependency(a, b)
    ModuleRootModificationUtil.addDependency(a, c, DependencyScope.TEST, false)
    val graph = ModuleManager.getInstance(projectFixture.get()).moduleGraph()
    assertThat(graph.nodes).containsExactlyInAnyOrder(a, b, c)
    assertThat(graph.getIn(a).asSequence().toList()).containsExactlyInAnyOrder(b, c)
    assertThat(graph.getOut(b).asSequence().toList()).containsExactly(a)
    assertThat(graph.getOut(c).asSequence().toList()).containsExactly(a)
    assertThat(graph.getIn(b)).isExhausted
    assertThat(graph.getIn(c)).isExhausted
    assertThat(graph.getOut(a)).isExhausted
  }

  @Test
  fun `module graph without tests`() {
    val a = projectFixture.get().createModule("a")
    val b = projectFixture.get().createModule("b")
    val c = projectFixture.get().createModule("c")
    ModuleRootModificationUtil.addDependency(a, b)
    ModuleRootModificationUtil.addDependency(a, c, DependencyScope.TEST, false)
    val graph = ModuleManager.getInstance(projectFixture.get()).moduleGraph(false)
    assertThat(graph.nodes).containsExactlyInAnyOrder(a, b, c)
    assertThat(graph.getIn(a).asSequence().toList()).containsExactly(b)
    assertThat(graph.getIn(b)).isExhausted
    assertThat(graph.getIn(c)).isExhausted
  }

  @Test
  fun `dependency comparator`() {
    val a = projectFixture.get().createModule("a")
    val b = projectFixture.get().createModule("b")
    val c = projectFixture.get().createModule("c")
    ModuleRootModificationUtil.addDependency(a, b)
    ModuleRootModificationUtil.addDependency(b, c, DependencyScope.TEST, false)
    val comparator = ModuleManager.getInstance(projectFixture.get()).moduleDependencyComparator()
    assertThat(comparator.compare(a, b)).isPositive
    assertThat(comparator.compare(b, c)).isPositive
  }

  @Test
  fun `clear cache`() {
    val a = projectFixture.get().createModule("a")
    val graph = ModuleManager.getInstance(projectFixture.get()).moduleGraph()
    assertThat(graph.nodes).containsExactly(a)
    val b = projectFixture.get().createModule("b")
    val graph2 = ModuleManager.getInstance(projectFixture.get()).moduleGraph()
    assertThat(graph2.nodes).containsExactlyInAnyOrder(a, b)
  }
}