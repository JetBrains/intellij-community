// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk

import com.intellij.idea.TestFor
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.workspace.WorkspaceModelChangeListener
import com.intellij.platform.backend.workspace.WorkspaceModelTopics
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.entities.LibraryEntity
import com.intellij.platform.workspace.storage.VersionedStorageChange
import com.intellij.platform.workspace.storage.entities
import com.intellij.python.junit5Tests.framework.pyProjectFixture
import com.intellij.python.pyproject.model.evolution.EvoPyProjectModel
import com.intellij.python.pyproject.model.evolution.PyInterpreterLibrarySync
import com.intellij.python.pyproject.model.evolution.setPythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreterRegistry
import com.intellij.python.sdk.backend.PythonInterpreterRoots
import com.intellij.python.sdk.backend.addMockPythonInterpreter
import com.intellij.python.sdk.backend.evolution.EvoPyProject
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKeyAppLevel
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.sdk.internal.PYTHON_MODULE_ID
import com.jetbrains.python.tools.sdkTools.PythonMockSdk
import com.jetbrains.python.tools.sdkTools.PythonMockSdkKeys
import com.jetbrains.python.tools.sdkTools.writeAddedPathsForTests
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Files

/**
 * The project excludes the `site-packages` under a class root of an interpreter that it uses, see
 * `sitePackagesToExclude`. A class root covers its whole tree, so the stdlib root of a virtual environment covers the
 * packages of its base interpreter too.
 *
 * The subclasses run the checks in each flow, see `python.interpreter.library.entries`.
 */
@TestFor(issues = ["PY-93818"])
internal abstract class PythonSitePackagesExclusionTest {
  protected val projectFixture = projectFixture(openAfterCreation = true)
  private val pyProjectFixture = projectFixture.pyProjectFixture()
  protected val tempDir = tempPathFixture()

  @Test
  fun `the site-packages under the stdlib root of an interpreter is excluded`(): Unit = timeoutRunBlocking {
    val lib = newDir("lib")
    val packageFile = newFile(newDir(lib, "site-packages"), "pkg.py")
    withMockInterpreter(listOf(lib.path)) {
      assertThat(isExcluded(packageFile)).isTrue()
    }
  }

  @Test
  fun `a site-packages that the interpreter has as a class root is not excluded`(): Unit = timeoutRunBlocking {
    val lib = newDir("lib")
    val sitePackages = newDir(lib, "site-packages")
    val packageFile = newFile(sitePackages, "pkg.py")
    withMockInterpreter(listOf(lib.path, sitePackages.path)) {
      assertThat(isExcluded(packageFile)).isFalse()
      assertThat(isInLibrary(packageFile)).isTrue()
    }
  }

  /** Runs [body] with a mock interpreter of the Python project whose `sys.path` is [sysPath], and its roots in the index. */
  protected suspend fun withMockInterpreter(sysPath: List<String>, body: suspend (PythonInterpreter) -> Unit) {
    val pyProject = pyProjectFixture.get()
    val registry = PythonInterpreterRegistry.getInstance(projectFixture.get())
    val sdk = PythonMockSdk.create()
    sdk.putUserData(PythonMockSdkKeys.SYS_PATH, sysPath)
    val interpreter = registry.addMockPythonInterpreter(pyProject, sdk)
    pyProject.setPythonInterpreter(interpreter)
    try {
      assertThat(updateInterpreterFacts(interpreter, projectFixture.get()).successOrNull).isNotNull()
      PyInterpreterLibrarySync.getInstance(projectFixture.get()).syncForTests()
      IndexingTestUtil.suspendUntilIndexesAreReady(projectFixture.get())
      body(interpreter)
    }
    finally {
      pyProject.setPythonInterpreter(null)
      registry.remove(interpreter)
    }
  }

  protected suspend fun isExcluded(file: VirtualFile): Boolean =
    readAction { ProjectFileIndex.getInstance(projectFixture.get()).isExcluded(file) }

  protected suspend fun isInLibrary(file: VirtualFile): Boolean =
    readAction { ProjectFileIndex.getInstance(projectFixture.get()).isInLibrary(file) }

  protected fun newDir(name: String): VirtualFile =
    checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(Files.createDirectories(tempDir.get().resolve(name))))

  protected fun newDir(parent: VirtualFile, name: String): VirtualFile =
    checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(Files.createDirectories(parent.toNioPath().resolve(name))))

  protected fun newFile(parent: VirtualFile, name: String): VirtualFile =
    checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(Files.createFile(parent.toNioPath().resolve(name))))
}

/** [PythonSitePackagesExclusionTest] in the legacy flow, where an SDK of the SDK table names the interpreter. */
@RegistryKeyAppLevel(key = "python.interpreter.library.entries", value = "false")
@Subsystems.Interpreters
@Layers.Functional
internal class PythonSitePackagesExclusionLegacyFlowTest : PythonSitePackagesExclusionTest() {
  /**
   * An SDK of the table that no module refers to excludes nothing. A virtual environment of the base interpreter has the
   * base stdlib root, without its `site-packages`, as a class root. It hid the packages of the base interpreter that
   * the project uses.
   */
  @Test
  fun `an unused virtual environment does not hide the packages of the used interpreter`(
    @TestDisposable disposable: Disposable,
  ): Unit = timeoutRunBlocking {
    val lib = newDir("lib")
    val sitePackages = newDir(lib, "site-packages")
    val packageFile = newFile(sitePackages, "pkg.py")
    val venv = PythonMockSdk.create()
    edtWriteAction {
      val modificator = venv.sdkModificator
      modificator.name = "PY-93818 unused virtual environment"
      modificator.removeAllRoots()
      modificator.addRoot(lib, OrderRootType.CLASSES)
      modificator.commitChanges()
      ProjectJdkTable.getInstance().addJdk(venv, disposable)
    }
    withMockInterpreter(listOf(lib.path, sitePackages.path)) {
      assertThat(isExcluded(packageFile)).isFalse()
      assertThat(isInLibrary(packageFile)).isTrue()
    }
  }

  /**
   * Two used SDKs share the stdlib root, and only the second one has its `site-packages` as a class root. The exclusion
   * of the first SDK follows the use and the roots of the second one.
   */
  @Test
  fun `the exclusion of an SDK follows the class roots of another used SDK`(
    @TestDisposable disposable: Disposable,
  ): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    val lib = newDir("lib")
    val sitePackages = newDir(lib, "site-packages")
    val packageFile = newFile(sitePackages, "pkg.py")
    val other = PythonMockSdk.create()
    edtWriteAction {
      setClassRoots(other, "PY-93818 other used SDK", lib, sitePackages)
      ProjectJdkTable.getInstance().addJdk(other, disposable)
    }
    withMockInterpreter(listOf(lib.path)) {
      assertThat(isExcluded(packageFile)).isTrue()

      edtWriteAction {
        val module = ModuleManager.getInstance(project).newModule(tempDir.get().resolve("other.iml"), PYTHON_MODULE_ID)
        ModuleRootModificationUtil.setModuleSdk(module, other)
      }
      assertThat(isExcluded(packageFile)).isFalse()

      edtWriteAction { setClassRoots(other, other.name, lib) }
      assertThat(isExcluded(packageFile)).isTrue()
    }
  }

  private fun setClassRoots(sdk: Sdk, name: String, vararg roots: VirtualFile) {
    val modificator = sdk.sdkModificator
    modificator.name = name
    modificator.removeAllRoots()
    roots.forEach { modificator.addRoot(it, OrderRootType.CLASSES) }
    modificator.commitChanges()
  }
}

/** [PythonSitePackagesExclusionTest] in the interpreter library flow, where the interpreter library holds the exclusions. */
@RegistryKeyAppLevel(key = "python.interpreter.library.entries", value = "true")
@Subsystems.Interpreters
@Layers.Functional
internal class PythonSitePackagesExclusionLibraryFlowTest : PythonSitePackagesExclusionTest() {
  @Test
  @TestFor(issues = ["PY-95197"])
  fun `only an existing directory is an excluded root of the library`(): Unit = timeoutRunBlocking {
    val lib = newDir("lib")
    val sitePackages = newDir(lib, "site-packages")
    val dynload = newDir(lib, "lib-dynload")
    withMockInterpreter(listOf(lib.path, dynload.path)) {
      assertThat(excludedLibraryRoots())
        .describedAs("the Libraries page draws a missing directory red, so the library names none")
        .containsExactly(sitePackages.url)
    }
  }

  @Test
  @TestFor(issues = ["PY-95197"])
  fun `a site-packages that appears later is excluded after the next sync`(): Unit = timeoutRunBlocking {
    val lib = newDir("lib")
    withMockInterpreter(listOf(lib.path)) {
      assertThat(excludedLibraryRoots()).isEmpty()

      val packageFile = newFile(newDir(lib, "site-packages"), "pkg.py")
      PyInterpreterLibrarySync.getInstance(projectFixture.get()).syncForTests()
      IndexingTestUtil.suspendUntilIndexesAreReady(projectFixture.get())

      assertThat(isExcluded(packageFile)).isTrue()
    }
  }

  @Test
  @TestFor(issues = ["PY-95458"])
  fun `a sync writes no roots that changed after it read them`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    val added = newDir("added")
    val addedLater = newDir("added-later")
    val packageFile = newFile(addedLater, "pkg.py")
    withMockInterpreter(listOf(newDir("lib").path)) { interpreter ->
      val evoPyProjects = EvoPyProjectModel.getInstance(project).snapshot().evoPyProjects.toList()
      writeAddedPathsForTests(project, interpreter, listOf(added.toNioPath()))
      var changed = false
      // The sync reads the roots of each project before it asks for the next one, so this change comes after the read.
      val changeAfterRead = sequence {
        yieldAll(evoPyProjects)
        if (!changed) {
          changed = true
          writeAddedPathsForTests(project, interpreter, listOf(added.toNioPath(), addedLater.toNioPath()))
        }
      }

      PyInterpreterLibrarySync.getInstance(project).syncForTests(changeAfterRead)

      assertThat(changed).isTrue()
      assertThat(isInLibrary(packageFile)).isTrue()
    }
  }

  @Test
  @TestFor(issues = ["PY-95458"])
  fun `a sync repeats when the roots change during its commit`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    val lib = newDir("lib")
    val packageFile = newFile(lib, "pkg.py")
    withMockInterpreter(listOf(lib.path)) {
      val evoPyProjects = EvoPyProjectModel.getInstance(project).snapshot().evoPyProjects.toList()
      val roots = PythonInterpreterRoots.getInstance(project)
      val registry = PythonInterpreterRegistry.getInstance(project)
      val other = registry.addMockPythonInterpreter(evoPyProjects.single().pyProject, PythonMockSdk.create(tempDir.get().resolve("other").toString()))
      try {
        // The first read of the sync is outdated: it has no project, so the sync removes the library.
        var reads = 0
        val outdatedFirst = Sequence { if (reads++ == 0) emptyList<EvoPyProject>().iterator() else evoPyProjects.iterator() }
        var changed = false
        project.messageBus.connect(disposable).subscribe(WorkspaceModelTopics.CHANGED, object : WorkspaceModelChangeListener {
          // It runs in the commit, after the check of the sync. The first read of the roots of an interpreter is a change.
          override fun beforeChanged(event: VersionedStorageChange) {
            if (changed || event.getChanges(LibraryEntity::class.java).isEmpty()) return
            val before = roots.changeCount
            roots.classRoots(other)
            changed = roots.changeCount != before
          }
        })

        PyInterpreterLibrarySync.getInstance(project).syncForTests(outdatedFirst)

        assertThat(changed).isTrue()
        assertThat(isInLibrary(packageFile)).isTrue()
      }
      finally {
        registry.remove(other)
      }
    }
  }

  /** The URLs of the excluded roots of the libraries of the project. */
  private fun excludedLibraryRoots(): List<String> =
    projectFixture.get().workspaceModel.currentSnapshot.entities<LibraryEntity>()
      .flatMap { it.excludedRoots }
      .map { it.url.url }
      .toList()
}
