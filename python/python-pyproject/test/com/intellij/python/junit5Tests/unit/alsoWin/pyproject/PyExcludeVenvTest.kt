package com.intellij.python.junit5Tests.unit.alsoWin.pyproject

import com.intellij.idea.TestFor
import com.intellij.openapi.module.Module
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.project.rootManager
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.platform.workspace.jps.entities.modifyModuleEntity
import com.intellij.python.pyproject.model.internal.platformBridge.startVenvExclusion
import com.intellij.python.pytools.common.FusId
import com.intellij.python.sdk.backend.PyInterpreterLibraryName
import com.intellij.python.sdk.backend.PythonInterpreterKey
import com.intellij.python.sdk.backend.interpreterOwnerProjectDir
import com.intellij.python.sdk.backend.setPyInterpreterDependency
import com.intellij.python.sdk.common.PyEnvRef
import com.intellij.python.sdk.common.PyInterpreterRef
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntilAssertSucceeds
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.python.junit5Tests.framework.pyProjectFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.utils.vfs.createDirectory
import com.intellij.testFramework.utils.vfs.createFile
import com.jetbrains.python.venvReader.VirtualEnvReader
import kotlinx.coroutines.delay
import org.hamcrest.MatcherAssert.assertThat
import org.hamcrest.Matchers.containsInAnyOrder
import org.assertj.core.api.Assertions
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds

@TestApplication
internal class PyExcludeVenvTest {
  private val tempDirFixture = tempPathFixture()
  private val pyProject by projectFixture().pyProjectFixture(tempDirFixture)
  private val module: Module get() = pyProject.residesOnModule

  @Test
  fun testExclude(): Unit = timeoutRunBlocking {
    val root = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(tempDirFixture.get())!!
    val dir1 = edtWriteAction { root.createDirectory(VirtualEnvReader.DEFAULT_VIRTUALENV_DIRNAME) }
    startVenvExclusion(module.project)
    val dir2 = edtWriteAction { root.createDirectory("fopp").createDirectory(VirtualEnvReader.DEFAULT_VIRTUALENV_DIRNAME) }

    while (module.rootManager.excludeRoots.size != 2) {
      delay(100.milliseconds)
    }
    assertThat("Wrong items excluded", module.rootManager.excludeRoots.toList(), containsInAnyOrder(dir1, dir2))
  }

  /**
   * A venv of any name in a content root is excluded by its `pyvenv.cfg`. A deeper directory with a `pyvenv.cfg`, such
   * as a test fixture, stays included. A content root that has a `pyvenv.cfg` stays included too.
   */
  @TestFor(issues = ["PY-83078"])
  @Test
  fun testExcludeVenvOfAnyNameByPyvenvCfg(): Unit = timeoutRunBlocking {
    val root = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(tempDirFixture.get())!!
    val venvBeforeStart = edtWriteAction {
      root.createFile("pyvenv.cfg")
      root.createDirectory("tests").createDirectory("fixture").createFile("pyvenv.cfg")
      root.createDirectory("env").also { it.createFile("pyvenv.cfg") }
    }
    startVenvExclusion(module.project)
    val venvAfterStart = edtWriteAction { root.createDirectory("venv").also { it.createFile("pyvenv.cfg") } }

    waitUntilAssertSucceeds("The venv directories are not excluded") {
      Assertions.assertThat(module.rootManager.excludeRoots).containsExactlyInAnyOrder(venvBeforeStart, venvAfterStart)
    }
  }

  /** The deletion of an excluded environment removes its exclusion. A directory of the same name made later is indexed. */
  @TestFor(issues = ["PY-94642"])
  @Test
  fun testDeletedVenvIsNoLongerExcluded(): Unit = timeoutRunBlocking {
    val root = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(tempDirFixture.get())!!
    val (kept, deleted) = edtWriteAction {
      root.createDirectory("kept").also { it.createFile("pyvenv.cfg") } to root.createDirectory("gone").also { it.createFile("pyvenv.cfg") }
    }
    startVenvExclusion(module.project)
    waitUntilAssertSucceeds("The venv directories are not excluded") {
      Assertions.assertThat(module.rootManager.excludeRoots).containsExactlyInAnyOrder(kept, deleted)
    }

    edtWriteAction { deleted.delete(this) }

    waitUntilAssertSucceeds("The exclusion of the deleted venv stays") {
      Assertions.assertThat(module.rootManager.excludeRootUrls).containsExactly(kept.url)
    }
  }

  /** The environment of the interpreter of the module keeps its exclusion: a recreate makes it again at that place. */
  @TestFor(issues = ["PY-94642"])
  @Test
  fun testDeletedVenvOfTheInterpreterStaysExcluded(): Unit = timeoutRunBlocking {
    val root = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(tempDirFixture.get())!!
    val venv = edtWriteAction { root.createDirectory("env").also { it.createFile("pyvenv.cfg") } }
    val venvUrl = venv.url
    val project = module.project
    val key = PythonInterpreterKey(tempDirFixture.get(), PyInterpreterRef.native(FusId("pip"), PyEnvRef("env")))
    val name = PyInterpreterLibraryName.of(checkNotNull(project.interpreterOwnerProjectDir), key)
    project.workspaceModel.update("Name the interpreter of the test module") { storage ->
      val entity = checkNotNull(storage.resolve(ModuleId(module.name)))
      storage.modifyModuleEntity(entity) { dependencies.setPyInterpreterDependency(name) }
    }
    startVenvExclusion(project)
    waitUntilAssertSucceeds("The venv directory is not excluded") {
      Assertions.assertThat(module.rootManager.excludeRoots).containsExactly(venv)
    }
    // Another deleted environment, so the test sees that the deletions were handled.
    val other = edtWriteAction { root.createDirectory("other").also { it.createFile("pyvenv.cfg") } }
    waitUntilAssertSucceeds("The other venv directory is not excluded") {
      Assertions.assertThat(module.rootManager.excludeRoots).containsExactlyInAnyOrder(venv, other)
    }

    edtWriteAction {
      venv.delete(this)
      other.delete(this)
    }

    waitUntilAssertSucceeds("The exclusion of the other deleted venv stays") {
      Assertions.assertThat(module.rootManager.excludeRootUrls).containsExactly(venvUrl)
    }
  }
}
