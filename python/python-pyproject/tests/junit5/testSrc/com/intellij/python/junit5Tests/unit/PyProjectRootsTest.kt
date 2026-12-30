// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("DEPRECATION") // The test reads PyProject.residesOnModule, as the facade does.

package com.intellij.python.junit5Tests.unit

import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.CustomizedDataContext
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.actionSystem.impl.Utils
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.python.junit5Tests.framework.pyProjectFixture
import com.intellij.python.pyproject.model.api.PyProjectDataKeys
import com.intellij.python.pyproject.model.evolution.EvoPyProjectModel
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.util.PlatformUtils
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.project.pyProject
import com.jetbrains.python.project.containsFile
import com.jetbrains.python.project.contentRoots
import com.jetbrains.python.project.contentScope
import com.jetbrains.python.project.excludeRoots
import com.jetbrains.python.project.findPyProjectByName
import com.jetbrains.python.project.findPyProjectForFile
import com.jetbrains.python.project.isMain
import com.jetbrains.python.project.sourceAndContentRoots
import com.jetbrains.python.project.sourceRoots
import com.jetbrains.python.project.testSourceRoots
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Path
import javax.swing.JPanel
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.time.Duration.Companion.seconds

/**
 * The roots, the module lookup and the name lookup of a [com.jetbrains.python.project.PyProject], and the new snapshot
 * after a root change.
 * The Python project has its base dir as the content root and the production source root. Most tests add a test
 * source root `tests` and an excluded root `build`. The main Python project is at the base dir of the project.
 */
@Subsystems.IDE
@Layers.Functional
@TestApplication
internal class PyProjectRootsTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val rootFixture = tempPathFixture()
  private val pyProjectFixture = projectFixture.pyProjectFixture(rootFixture)
  private val otherRootFixture = tempPathFixture()
  private val otherModuleFixture = projectFixture.moduleFixture(otherRootFixture, addPathToSourceRoot = true)
  private val mainPyProjectFixture = projectFixture.pyProjectFixture()

  private val pyProject get() = pyProjectFixture.get()

  @Test
  fun `the roots of a Python project come from its module`(): Unit = timeoutRunBlocking {
    val roots = addTestAndExcludedRoots()

    readAction {
      assertThat(pyProject.contentRoots).containsExactly(roots.base)
      assertThat(pyProject.sourceRoots(includingTests = false)).containsExactly(roots.base)
      assertThat(pyProject.sourceRoots(includingTests = true)).containsExactlyInAnyOrder(roots.base, roots.tests)
      assertThat(pyProject.sourceRoots()).containsExactlyInAnyOrder(roots.base, roots.tests)
      assertThat(pyProject.testSourceRoots).containsExactly(roots.tests)
      assertThat(pyProject.excludeRoots).containsExactly(roots.build)
    }
  }

  @Test
  fun `a directory that is a production root and a test root of two entries is a test source root`(): Unit = timeoutRunBlocking {
    val shared = newDir(rootFixture.get().resolve("shared"))
    ModuleRootModificationUtil.updateModel(pyProject.residesOnModule) { model ->
      model.contentEntries.single().addSourceFolder(shared, false)
      model.addContentEntry(shared).addSourceFolder(shared, true)
    }

    readAction {
      assertThat(pyProject.sourceRoots(includingTests = false)).contains(shared)
      assertThat(pyProject.testSourceRoots).containsExactly(shared)
    }
  }

  @Test
  fun `the source and content roots have the source roots first and each root once`(): Unit = timeoutRunBlocking {
    val roots = addTestAndExcludedRoots()

    readAction {
      // The base dir is a source root and the content root, so it occurs once, at its place among the source roots.
      assertThat(pyProject.sourceAndContentRoots.toList())
        .containsExactlyInAnyOrder(roots.base, roots.tests)
        .containsExactlyElementsOf(pyProject.sourceRoots())
    }
  }

  @Test
  fun `the source and content roots end with a content root that is no source root`(): Unit = timeoutRunBlocking {
    val roots = addTestAndExcludedRoots()
    ModuleRootModificationUtil.updateModel(pyProject.residesOnModule) { model ->
      val entry = model.contentEntries.single()
      entry.removeSourceFolder(entry.sourceFolders.single { it.file == roots.base })
    }

    readAction {
      assertThat(pyProject.sourceAndContentRoots.toList()).containsExactly(roots.tests, roots.base)
    }
  }

  @Test
  fun `a Python project contains a file of its content and no excluded or outside file`(): Unit = timeoutRunBlocking {
    val roots = addTestAndExcludedRoots()
    val inBase = newFile(rootFixture.get().resolve("main.py"))
    val inTests = newFile(rootFixture.get().resolve("tests/test_main.py"))
    val inBuild = newFile(rootFixture.get().resolve("build/generated.py"))
    val outside = newFile(otherRootFixture.get().resolve("other.py"))

    readAction {
      assertThat(pyProject.containsFile(roots.base)).isTrue()
      assertThat(pyProject.containsFile(inBase)).isTrue()
      assertThat(pyProject.containsFile(inTests)).isTrue()
      assertThat(pyProject.containsFile(roots.build)).isFalse()
      assertThat(pyProject.containsFile(inBuild)).isFalse()
      assertThat(pyProject.containsFile(outside)).isFalse()
    }
  }

  @Test
  fun `the content scope has a file of the content and no file that is excluded, outside or in a nested project`(): Unit = timeoutRunBlocking {
    val roots = addTestAndExcludedRoots()
    val inBase = newFile(rootFixture.get().resolve("main.py"))
    val inTests = newFile(rootFixture.get().resolve("tests/test_main.py"))
    val inBuild = newFile(rootFixture.get().resolve("build/generated.py"))
    val outside = newFile(otherRootFixture.get().resolve("other.py"))
    val inNested = newFile(rootFixture.get().resolve("nested/nested.py"))
    ModuleRootModificationUtil.updateModel(otherModuleFixture.get()) { it.addContentEntry(inNested.parent) }

    readAction {
      val scope = pyProject.contentScope
      assertThat(listOf(inBase, inTests, inBuild, outside, inNested, roots.build).filter { it in scope }).containsExactly(inBase, inTests)
      assertThat(scope).isEqualTo(pyProject.contentScope).isNotEqualTo(mainPyProjectFixture.get().contentScope)
      assertThat(scope.isSearchInLibraries).isFalse()
    }
  }

  @Test
  fun `a PSI element gives the Python project of its module`(): Unit = timeoutRunBlocking {
    val inBase = newFile(rootFixture.get().resolve("main.py"))
    val inOtherModule = newFile(otherRootFixture.get().resolve("other.py"))

    readAction {
      val psiManager = PsiManager.getInstance(pyProject.project)
      assertThat(psiManager.findFile(inBase)!!.pyProject).isEqualTo(pyProject)
      assertThat(psiManager.findFile(inOtherModule)!!.pyProject).isEqualTo(otherModuleFixture.get().pyProject)
    }
  }

  @Test
  fun `a file of a project gives the Python project of its module`(): Unit = timeoutRunBlocking {
    val inBase = newFile(rootFixture.get().resolve("main.py"))
    val inOtherModule = newFile(otherRootFixture.get().resolve("other.py"))

    readAction {
      assertThat(pyProject.project.findPyProjectForFile(inBase)).isEqualTo(pyProject)
      assertThat(pyProject.project.findPyProjectForFile(inOtherModule)).isEqualTo(otherModuleFixture.get().pyProject)
    }
  }

  @Test
  fun `the roots of a Python project whose module is removed are empty`(): Unit = timeoutRunBlocking {
    val roots = addTestAndExcludedRoots()
    val inBase = newFile(rootFixture.get().resolve("main.py"))
    val module = pyProject.residesOnModule
    edtWriteAction { ModuleManager.getInstance(module.project).disposeModule(module) }

    readAction {
      assertThat(pyProject.contentRoots).isEmpty()
      assertThat(pyProject.sourceRoots(includingTests = false)).isEmpty()
      assertThat(pyProject.sourceRoots(includingTests = true)).isEmpty()
      assertThat(pyProject.testSourceRoots).isEmpty()
      assertThat(pyProject.excludeRoots).isEmpty()
      assertThat(pyProject.sourceAndContentRoots).isEmpty()
      assertThat(pyProject.containsFile(roots.base)).isFalse()
      assertThat(pyProject.containsFile(inBase)).isFalse()
    }
  }

  @Test
  fun `a Python module is a Python project at its content root`() {
    val pyProjectOfModule = pyProject.residesOnModule.pyProject

    assertThat(pyProjectOfModule).isEqualTo(pyProject)
    assertThat(pyProjectOfModule?.baseDir).isEqualTo(rootFixture.get())
  }

  @Test
  fun `a module of another type without an interpreter is a Python project only in PyCharm`() {
    // In PyCharm every module with a content root is a Python project.
    assertThat(otherModuleFixture.get().pyProject != null).isEqualTo(PlatformUtils.isPyCharm())
  }

  @Test
  fun `only the Python project at the base dir of the project is main`() {
    assertThat(mainPyProjectFixture.get().isMain).isTrue()
    assertThat(pyProject.isMain).isFalse()
  }

  @Test
  fun `the module of the context takes precedence over the selected file`(): Unit = timeoutRunBlocking {
    val file = readAction { mainPyProjectFixture.get().contentRoots.single() }
    val context = CustomizedDataContext.withSnapshot(DataContext.EMPTY_CONTEXT) { sink ->
      sink[PlatformCoreDataKeys.MODULE] = pyProject.residesOnModule
      sink[CommonDataKeys.PROJECT] = pyProject.project
      sink[CommonDataKeys.VIRTUAL_FILE] = file
    }

    assertThat(readAction { context.getData(PyProjectDataKeys.PY_PROJECT) }).isEqualTo(pyProject)
  }

  @Test
  fun `the data context gives the Python project of its module in a background thread`(): Unit = timeoutRunBlocking {
    val module = pyProject.residesOnModule
    val context = CustomizedDataContext.withSnapshot(DataContext.EMPTY_CONTEXT) { sink -> sink[PlatformCoreDataKeys.MODULE] = module }

    val fromContext = withContext(Dispatchers.Default) { readAction { context.getData(PyProjectDataKeys.PY_PROJECT) } }

    assertThat(fromContext).isEqualTo(pyProject)
  }

  @Test
  fun `the data context gives the Python project of its module on the EDT`(): Unit = timeoutRunBlocking {
    val module = pyProject.residesOnModule
    val component = object : JPanel(), UiDataProvider {
      override fun uiDataSnapshot(sink: DataSink) {
        sink[PlatformCoreDataKeys.MODULE] = module
      }
    }

    val fromContext = withContext(Dispatchers.EDT) { Utils.createAsyncDataContext(component).getData(PyProjectDataKeys.PY_PROJECT) }

    assertThat(fromContext).isEqualTo(pyProject)
  }

  @Test
  fun `a Python project is found by its name`() {
    val project = projectFixture.get()

    assertThat(project.findPyProjectByName(pyProject.name)).isEqualTo(pyProject)
    assertThat(project.findPyProjectByName(otherModuleFixture.get().name) != null).isEqualTo(PlatformUtils.isPyCharm())
    assertThat(project.findPyProjectByName("no such project")).isNull()
  }

  @Test
  fun `the snapshot flow emits after a source root is added to a Python module`(): Unit = timeoutRunBlocking {
    val src = newDir(rootFixture.get().resolve("src"))
    val model = EvoPyProjectModel.getInstance(projectFixture.get())
    // The first snapshot can come after the change. Wait for it, so the dropped snapshot is one from before the change.
    model.snapshot()
    val snapshots = model.snapshotFlow()
    // The unconfined start reads the current snapshot before async returns, so the second snapshot follows the change.
    val change = async(Dispatchers.Unconfined) { snapshots.drop(1).first() }

    ModuleRootModificationUtil.updateModel(pyProject.residesOnModule) { model ->
      model.contentEntries.single().addSourceFolder(src, false)
    }

    withTimeout(10.seconds) { change.await() }
    readAction {
      assertThat(pyProject.sourceRoots(includingTests = false)).contains(src)
    }
  }

  private class Roots(val base: VirtualFile, val tests: VirtualFile, val build: VirtualFile)

  private suspend fun addTestAndExcludedRoots(): Roots {
    val root = rootFixture.get()
    val roots = Roots(base = newDir(root), tests = newDir(root.resolve("tests")), build = newDir(root.resolve("build")))
    ModuleRootModificationUtil.updateModel(pyProject.residesOnModule) { model ->
      val entry = model.contentEntries.single()
      entry.addSourceFolder(roots.tests, true)
      entry.addExcludeFolder(roots.build)
    }
    return roots
  }

  private suspend fun newDir(path: Path): VirtualFile = withContext(Dispatchers.IO) {
    path.createDirectories()
    VfsUtil.findFile(path, true) ?: error("No $path in VFS")
  }

  private suspend fun newFile(path: Path): VirtualFile = withContext(Dispatchers.IO) {
    path.parent.createDirectories()
    path.createFile()
    VfsUtil.findFile(path, true) ?: error("No $path in VFS")
  }
}
