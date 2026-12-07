
// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.module

import com.intellij.ide.projectView.impl.ModuleGroup
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.module.EmptyModuleType
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleGrouper
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.project.stateStore
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Test

@TestApplication
class ExplicitModuleGroupTest {
  private val projectFixture = projectFixture(openAfterCreation = true)

  private val myProject: Project get() = projectFixture.get()

  @Test
  fun `test single module`() {
    val module = createModuleInGroup("module", "a", "b")
    val path = ModuleManager.getInstance(myProject).getModuleGroupPath(module)!!
    assertArrayEquals(path, arrayOf("a", "b"))

    val parentGroup = ModuleGroup(listOf("a"))
    assertThat(parentGroup.modulesInGroup(myProject, false)).isEmpty()
    assertThat(parentGroup.modulesInGroup(myProject)).isEmpty()
    assertThat(parentGroup.modulesInGroup(myProject, true)).containsExactlyInAnyOrder(module)

    val group = parentGroup.childGroups(grouper).single()
    assertArrayEquals(group.groupPath, arrayOf("a", "b"))
    assertThat(group.modulesInGroup(grouper, false)).containsExactlyInAnyOrder(module)
    assertThat(group.modulesInGroup(myProject)).containsExactlyInAnyOrder(module)
    assertThat(group.childGroups(grouper)).isEmpty()
    assertThat(group.childGroups(myProject)).isEmpty()
  }

  @Test
  fun `test two modules`() {
    val module1 = createModuleInGroup("module1", "a")
    val module2 = createModuleInGroup("module2", "a", "b")

    val parentGroup = ModuleGroup(listOf("a"))
    assertThat(parentGroup.modulesInGroup(myProject, false)).containsExactlyInAnyOrder(module1)
    assertThat(parentGroup.modulesInGroup(myProject)).containsExactlyInAnyOrder(module1)
    assertThat(parentGroup.modulesInGroup(myProject, true)).containsExactlyInAnyOrder(module1, module2)

    assertArrayEquals(arrayOf("a", "b"), parentGroup.childGroups(myProject).single().groupPath)
    val group = parentGroup.childGroups(grouper).single()
    assertArrayEquals(group.groupPath, arrayOf("a", "b"))
    assertThat(group.modulesInGroup(myProject, false)).containsExactlyInAnyOrder(module2)
    assertThat(group.modulesInGroup(myProject)).containsExactlyInAnyOrder(module2)
    assertThat(group.childGroups(grouper)).isEmpty()
    assertThat(group.childGroups(myProject)).isEmpty()
  }

  private val grouper: ModuleGrouper
    get() = ModuleGrouper.instanceFor(myProject)

  private fun createModuleInGroup(name: String, vararg path: String): Module {
    val module = createModule(name)
    val model = ModuleManager.getInstance(myProject).getModifiableModel()
    model.setModuleGroupPath(module, path)
    WriteAction.runAndWait<RuntimeException> { model.commit() }
    return module
  }

  private fun createModule(name: String): Module {
    val project = myProject
    val module = WriteAction.computeAndWait<Module, RuntimeException> {
      ModuleManager.getInstance(project).newModule(project.stateStore.projectBasePath.resolve("$name.iml"), EmptyModuleType.EMPTY_MODULE)
    }
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    return module
  }
}
