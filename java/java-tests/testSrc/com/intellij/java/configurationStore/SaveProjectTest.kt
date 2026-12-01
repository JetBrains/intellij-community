// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.configurationStore

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.module.EmptyModuleType
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.addProjectLevelLibrary
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.removeModule
import com.intellij.util.io.assertMatches
import com.intellij.util.io.directoryContentOf
import com.intellij.util.io.impl.FileTextMatchers
import org.junit.jupiter.api.Test
import kotlin.io.path.invariantSeparatorsPathString

/**
 * This class actually doesn't depend on Java. It's located in intellij.java.tests module because if Java plugin is enabled additional elements
 * are added to iml file (e.g. 'exclude-output' tag) so if this test is located in a platform module it'll give different results depending
 * on whether there is Java plugin in runtime classpath or not.
 */
@TestApplication
class SaveProjectTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)
  private val project by projectFixture
  private val projectDir by projectDirFixture

  @Test
  fun `save single module`() {
    project.createModule("foo")
    project.saveProjectState()
    assertMatches("single-module")
  }

  @Test
  fun `save module with group`() {
    val module = project.createModule("foo")
    fun setGroupPath(path: Array<String>?) {
      runWriteActionAndWait {
        val model = ModuleManager.getInstance(project).getModifiableModel()
        model.setModuleGroupPath(module, path)
        model.commit()
      }
    }

    setGroupPath(arrayOf("group"))
    project.saveProjectState()
    assertMatches("module-in-group")

    setGroupPath(arrayOf("group", "subGroup"))
    project.saveProjectState()
    assertMatches("module-in-sub-group")

    setGroupPath(null)
    project.saveProjectState()
    assertMatches("single-module")
  }

  @Test
  fun `save detached module`() {
    project.createModule("foo")
    val module = project.createModule("bar")
    project.saveProjectState()
    project.removeModule(module)
    project.saveProjectState()
    assertMatches("detached-module")
  }

  @Test
  fun `save single library`() {
    project.addProjectLevelLibrary("foo") {
      it.addRoot(VfsUtil.pathToUrl(projectDir.resolve("lib/classes").invariantSeparatorsPathString),
                 OrderRootType.CLASSES)
    }
    project.saveProjectState()
    assertMatches("single-library")
  }

  @Test
  fun `save renamed module`() {
    val model = runReadAction { ModuleManager.getInstance(project).getModifiableModel() }
    val module = model.newModule(projectDir.resolve("foo/foo.iml"), EmptyModuleType.EMPTY_MODULE)
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    model.renameModule(module, "bar")
    runWriteActionAndWait { model.commit() }
    project.saveProjectState()
    assertMatches("single-module-renamed")
  }

  private fun assertMatches(name: String) {
    projectDir.assertMatches(
      directoryContentOf(configurationStoreTestDataRoot.resolve(name)),
      fileTextMatcher = FileTextMatchers.lines)
  }
}