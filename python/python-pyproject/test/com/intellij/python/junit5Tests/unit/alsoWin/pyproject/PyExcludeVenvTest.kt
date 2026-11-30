package com.intellij.python.junit5Tests.unit.alsoWin.pyproject

import com.intellij.idea.TestFor
import com.intellij.openapi.module.Module
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.project.rootManager
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.python.pyproject.model.internal.platformBridge.startVenvExclusion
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
}
