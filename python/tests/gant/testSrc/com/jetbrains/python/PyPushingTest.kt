// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python

import com.jetbrains.python.fixtures.addMockPythonInterpreterForTests
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.impl.FilePropertyPusher
import com.intellij.openapi.util.ThrowableComputable
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.assertions.Assertions
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.writeChild
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.impl.PythonLanguageLevelPusher
import com.jetbrains.python.fixtures.awaitPythonInterpreters
import com.jetbrains.python.tools.sdkTools.PythonMockSdk
import org.junit.jupiter.api.Test

@Subsystems.IDE
@Layers.Functional
@TestApplication
@RegistryKey(key = "python.interpreter.library.entries", value = "true")
class PyPushingTest {
  /**
   * The test sets the interpreter of the module as the interpreter library flow does: it adds no SDK to the table.
   */
  private val projectDirFixture = tempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)

  val project: Project get() = projectFixture.get()

  @Test
  fun `language level shouldn't be pushed into excluded directories`() {
    val module = createPythonModule("moduleName")
    val contentRootDir = newVirtualDirectory("contentRoot")
    PsiTestUtil.addContentRoot(module, contentRootDir)

    ModuleRootModificationUtil.updateExcludedFolders(module, contentRootDir, emptyList(), listOf(contentRootDir.url + "/excluded"))
    val excludedDir = newVirtualDirectory("contentRoot/excluded")
    excludedDir.writeChild("someDir/ExcludedFile.py", "")
    val languageLevel = LanguageLevel.PYTHON312
    val sdk = PythonMockSdk.create(languageLevel)
    addMockPythonInterpreterForTests(module, sdk)
    awaitPythonInterpreters(project)
    IndexingTestUtil.waitUntilIndexesAreReady(project)

    val pusher = FilePropertyPusher.EP_NAME.findExtension(PythonLanguageLevelPusher::class.java)
    Assertions.assertThat(pusher).withFailMessage("Failed to find pusher").isNotNull
    val key = pusher!!.filePropertyKey
    Assertions.assertThat(key.getPersistentValue(contentRootDir)).isEqualTo(languageLevel)
    Assertions.assertThat(key.getPersistentValue(excludedDir)).withFailMessage {
      "Directory $excludedDir is excluded before creation, " +
      "and should have no language version pushed"
    }.isNull()
    val child = excludedDir.findChild("someDir")
    Assertions.assertThat(key.getPersistentValue(child)).withFailMessage {
      "Directory $child is under excluded directory, " +
      "and should have no language version pushed"
    }.isNull()
  }

  /** Creates a new directory at [relativePath] in the project directory, and returns its virtual file. */
  private fun newVirtualDirectory(relativePath: String): VirtualFile {
    val root = checkNotNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(projectDirFixture.get()))
    val existing = root.findFileByRelativePath(relativePath)
    require(existing == null) { "Already exists: ${existing!!.path}" }
    return VfsTestUtil.createDir(root, relativePath)
  }

  private fun createPythonModule(moduleName: String): Module {
    val moduleRoot = newVirtualDirectory(moduleName)
    return WriteCommandAction.writeCommandAction(project).compute(
      ThrowableComputable<Module, RuntimeException> {
        val moduleModel = ModuleManager.getInstance(project).getModifiableModel()
        val module = moduleModel.newModule(moduleRoot.toNioPath().resolve("$moduleName.iml"), PythonModuleTypeBase.getInstance().id)
        moduleModel.commit()
        module
      }
    )
  }
}