// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.openapi.roots

import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.DependencyScope
import com.intellij.openapi.roots.JavaProjectDependenciesAnalyzer
import com.intellij.openapi.roots.ModuleRootModificationUtil.addDependency
import com.intellij.testFramework.assertions.Assertions.assertThat
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import org.junit.jupiter.api.Test

@TestApplication
class RemoveDuplicatingDependenciesTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)
  private val project by projectFixture

  @Test
  fun `duplicating items`() {
    val module = project.createModule()
    check(listOf(module, module), module)
  }

  @Test
  fun `honor scope and exported flag`() {
    val a = project.createModule("a")
    val b = project.createModule("b")
    val c = project.createModule("c")
    val d = project.createModule("d")
    val e = project.createModule("e")
    addDependency(a, b)
    addDependency(a, c, DependencyScope.RUNTIME, false)
    addDependency(a, d, DependencyScope.COMPILE, true)
    check(listOf(a, b, c, d, e), a, b, c, e)
  }

  @Test
  fun `transitive dependencies`() {
    val a = project.createModule("a")
    val b1 = project.createModule("b1")
    val b2 = project.createModule("b2")
    val c1 = project.createModule("c1")
    val c2 = project.createModule("c2")
    addDependency(a, b1, DependencyScope.COMPILE, true)
    addDependency(b1, b2, DependencyScope.COMPILE, true)
    addDependency(a, c1, DependencyScope.COMPILE, true)
    addDependency(c1, c2)
    check(listOf(a, b2, c2), a, c2)
  }

  @Test
  fun `simple cycle`() {
    val a = project.createModule("a")
    val b = project.createModule("b")
    val c = project.createModule("c")
    addDependency(a, b, DependencyScope.COMPILE, true)
    addDependency(b, c)
    addDependency(c, a, DependencyScope.COMPILE, true)
    check(listOf(a, b, c), c)
  }
  @Test
  fun `dominated cycle`() {
    val a = project.createModule("a")
    val b1 = project.createModule("b1")
    val b2 = project.createModule("b2")
    val b3 = project.createModule("b3")
    val c = project.createModule("c")
    addDependency(a, b1, DependencyScope.COMPILE, true)
    addDependency(b1, b2, DependencyScope.COMPILE, true)
    addDependency(b2, b3, DependencyScope.COMPILE, true)
    addDependency(b3, b1, DependencyScope.COMPILE, true)
    addDependency(b3, c, DependencyScope.COMPILE, true)
    check(listOf(a, b1, b2, b3, c), a)
  }

  @Test
  fun `cycle with dependency`() {
    val b1 = project.createModule("b1")
    val b2 = project.createModule("b2")
    val b3 = project.createModule("b3")
    val c = project.createModule("c")
    addDependency(b1, b2, DependencyScope.COMPILE, true)
    addDependency(b2, b3, DependencyScope.COMPILE, true)
    addDependency(b3, b1, DependencyScope.COMPILE, true)
    addDependency(b3, c, DependencyScope.COMPILE, true)
    check(listOf(b1, b2, b3, c), b1)
  }

  @Test
  fun `cycle and separate item`() {
    val a = project.createModule("a")
    val b1 = project.createModule("b1")
    val b2 = project.createModule("b2")
    val b3 = project.createModule("b3")
    addDependency(b1, b2, DependencyScope.COMPILE, true)
    addDependency(b2, b3, DependencyScope.COMPILE, true)
    addDependency(b3, b1, DependencyScope.COMPILE, true)
    check(listOf(a, b1, b2, b3), a, b1)
  }

  private fun check(dependencies: List<Module>, vararg module: Module) {
    assertThat(JavaProjectDependenciesAnalyzer.removeDuplicatingDependencies(dependencies)).containsExactlyInAnyOrder(*module)
  }
}