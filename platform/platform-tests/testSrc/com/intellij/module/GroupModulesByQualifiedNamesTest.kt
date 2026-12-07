/*
 * Copyright 2000-2017 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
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
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class GroupModulesByQualifiedNamesTest {
  private val projectFixture = projectFixture(openAfterCreation = true)

  private val myProject: Project get() = projectFixture.get()

  @Test
  fun `test single module`() {
    val module = createModule("a.b.module")
    assertEquals("module", grouper.getShortenedName(module))

    val parentGroup = ModuleGroup(listOf("a"))
    assertThat(parentGroup.modulesInGroup(grouper, false)).isEmpty()
    assertThat(parentGroup.modulesInGroup(myProject, false)).isEmpty()
    assertThat(parentGroup.modulesInGroup(grouper, true)).containsExactlyInAnyOrder(module)

    val group = parentGroup.childGroups(grouper).single()
    assertArrayEquals(group.groupPath, arrayOf("a", "b"))
    assertArrayEquals(parentGroup.childGroups(myProject).single().groupPath, arrayOf("a", "b"))
    assertThat(group.modulesInGroup(grouper, false)).containsExactlyInAnyOrder(module)
    assertThat(group.modulesInGroup(myProject)).containsExactlyInAnyOrder(module)
    assertThat(group.childGroups(grouper)).isEmpty()
    assertThat(group.childGroups(myProject)).isEmpty()
  }

  @Test
  fun `test two modules`() {
    val module1 = createModule("a.module1")
    val module2 = createModule("a.b.module2")

    assertEquals("module1", grouper.getShortenedName(module1))
    assertEquals("module2", grouper.getShortenedName(module2))

    val parentGroup = ModuleGroup(listOf("a"))
    assertThat(parentGroup.modulesInGroup(grouper, false)).containsExactlyInAnyOrder(module1)
    assertThat(parentGroup.modulesInGroup(myProject)).containsExactlyInAnyOrder(module1)
    assertThat(parentGroup.modulesInGroup(grouper, true)).containsExactlyInAnyOrder(module1, module2)

    val group = parentGroup.childGroups(grouper).single()
    assertArrayEquals(group.groupPath, arrayOf("a", "b"))
    assertArrayEquals(parentGroup.childGroups(myProject).single().groupPath, arrayOf("a", "b"))
    assertThat(group.modulesInGroup(grouper, false)).containsExactlyInAnyOrder(module2)
    assertThat(group.modulesInGroup(myProject)).containsExactlyInAnyOrder(module2)
    assertThat(group.childGroups(grouper)).isEmpty()
    assertThat(group.childGroups(myProject)).isEmpty()
  }

  @Test
  fun `test module as a group`() {
    val module1 = createModule("a.foo")
    val module2 = createModule("a.foo.bar")
    val module3 = createModule("a.foo.bar.baz")

    assertEquals("foo", grouper.getShortenedName(module1))
    assertEquals("bar", grouper.getShortenedName(module2))
    assertEquals("baz", grouper.getShortenedName(module3))

    val parentGroup = ModuleGroup(listOf("a"))
    assertThat(parentGroup.modulesInGroup(grouper, false)).containsExactlyInAnyOrder(module1, module2, module3)
    assertThat(parentGroup.modulesInGroup(myProject)).containsExactlyInAnyOrder(module1, module2, module3)
    assertThat(parentGroup.modulesInGroup(grouper, true)).containsExactlyInAnyOrder(module1, module2, module3)

    assertThat(parentGroup.childGroups(grouper)).isEmpty()
    assertThat(parentGroup.childGroups(myProject)).isEmpty()
  }

  @Test
  fun `test module as a group with deep ancestor`() {
    val module1 = createModule("a.foo")
    val module2 = createModule("a.foo.bar.baz")

    assertEquals("foo", grouper.getShortenedName(module1))
    assertEquals("baz", grouper.getShortenedName(module2))

    val parentGroup = ModuleGroup(listOf("a"))
    assertThat(parentGroup.modulesInGroup(grouper, false)).containsExactlyInAnyOrder(module1, module2)
    assertThat(parentGroup.modulesInGroup(myProject)).containsExactlyInAnyOrder(module1, module2)
    assertThat(parentGroup.modulesInGroup(grouper, true)).containsExactlyInAnyOrder(module1, module2)

    assertThat(parentGroup.childGroups(grouper)).isEmpty()
    assertThat(parentGroup.childGroups(myProject)).isEmpty()
  }

  @Test
  fun `test grand parent group`() {
    val module1 = createModule("a.foo.x.m1")
    val module2 = createModule("a.foo.x.m2")
    val module3 = createModule("a.bar.x.m3")
    val module4 = createModule("a.bar.x.m4")

    val parentGroup = ModuleGroup(listOf("a"))
    assertThat(parentGroup.modulesInGroup(grouper, false)).isEmpty()
    assertThat(parentGroup.modulesInGroup(myProject)).isEmpty()
    assertThat(parentGroup.modulesInGroup(grouper, true)).containsExactlyInAnyOrder(module1, module2, module3, module4)

    val fooGroup = ModuleGroup(listOf("a", "foo"))
    val barGroup = ModuleGroup(listOf("a", "bar"))
    assertThat(parentGroup.childGroups(grouper)).containsExactlyInAnyOrder(fooGroup, barGroup)
    assertThat(parentGroup.childGroups(myProject)).containsExactlyInAnyOrder(fooGroup, barGroup)
    val fooXGroup = ModuleGroup(listOf("a", "foo", "x"))
    val barXGroup = ModuleGroup(listOf("a", "bar", "x"))
    assertThat(fooGroup.childGroups(grouper)).containsExactlyInAnyOrder(fooXGroup)
    assertThat(fooGroup.childGroups(myProject)).containsExactlyInAnyOrder(fooXGroup)
    assertThat(barGroup.childGroups(grouper)).containsExactlyInAnyOrder(barXGroup)
    assertThat(barGroup.childGroups(myProject)).containsExactlyInAnyOrder(barXGroup)
  }

  @Test
  fun `test names with incorrect chars after dots`() {
    val module1 = createModule("a.foo-1.2")
    val module2 = createModule("a.foo-1.3")

    assertEquals("foo-1.2", grouper.getShortenedName(module1))
    assertEquals("foo-1.3", grouper.getShortenedName(module2))

    val parentGroup = ModuleGroup(listOf("a"))
    assertThat(parentGroup.modulesInGroup(grouper, false)).containsExactlyInAnyOrder(module1, module2)
    assertThat(parentGroup.modulesInGroup(myProject)).containsExactlyInAnyOrder(module1, module2)
    assertThat(parentGroup.modulesInGroup(grouper, true)).containsExactlyInAnyOrder(module1, module2)

    assertThat(parentGroup.childGroups(grouper)).isEmpty()
    assertThat(parentGroup.childGroups(myProject)).isEmpty()
  }

  private val grouper: ModuleGrouper
    get() = getQualifiedNameModuleGrouper(myProject)

  private fun createModule(name: String): Module {
    val project = myProject
    val module = WriteAction.computeAndWait<Module, RuntimeException> {
      ModuleManager.getInstance(project).newModule(project.stateStore.projectBasePath.resolve("$name.iml"), EmptyModuleType.EMPTY_MODULE)
    }
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    return module
  }
}
