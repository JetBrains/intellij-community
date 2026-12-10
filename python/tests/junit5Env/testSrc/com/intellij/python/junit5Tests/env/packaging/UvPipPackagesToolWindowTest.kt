// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.env.packaging

import com.intellij.idea.TestFor
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.python.junit5Tests.framework.env.PyEnvTestCase
import com.intellij.python.junit5Tests.framework.env.RequiresUv
import com.intellij.python.junit5Tests.framework.env.pyEnvironmentFixture
import com.intellij.python.junit5Tests.framework.pyProjectFixture
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.test.env.junit5.pyUvVenvFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntilAssertSucceeds
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.registryKeyFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.getOrThrow
import com.jetbrains.python.packaging.management.PythonPackageManager
import com.jetbrains.python.packaging.toolwindow.PyPackagingToolWindowService
import com.jetbrains.python.packaging.toolwindow.model.DependencyGroupNode
import com.jetbrains.python.packaging.toolwindow.model.InstallablePackage
import com.jetbrains.python.packaging.toolwindow.model.InstalledPackage
import com.jetbrains.python.packaging.toolwindow.model.LoadingNode
import com.jetbrains.python.packaging.toolwindow.model.ModuleDependencyDisplayablePackage
import com.jetbrains.python.packaging.toolwindow.model.RequirementPackage
import com.jetbrains.python.packaging.toolwindow.model.UndeclaredPackagesGroup
import com.jetbrains.python.packaging.toolwindow.model.WorkspaceMember
import com.jetbrains.python.sdk.uv.UvMode
import com.jetbrains.python.sdk.uv.UvPipPackageManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * The Python Packages tool window of a uv environment in uv pip mode follows a change of `requirements.txt` without
 * Reload Packages (PY-94764). Regression lock.
 *
 * The environment holds `six`, `tabulate` and `colorama`, and nothing else: `uv venv` installs no pip. Each test installs
 * them from `packages.txt`, a file that the manager does not track.
 *
 * A change of `requirements.txt` changes no installed package and no outdated package. So only the change of the declared
 * packages can update the tool window.
 */
@PyEnvTestCase
@Subsystems.Packaging
@Components.Uv
@Layers.Functional
@RequiresUv
@TestFor(issues = ["PY-94764"], classes = [PyPackagingToolWindowService::class])
class UvPipPackagesToolWindowTest {
  // PyCharm turns the model on. Off, the tool window shows a flat list with no undeclared group.
  private val pyProjectModelKey = registryKeyFixture("intellij.python.pyproject.model") { setValue("[off|on*|ask]") }
  private val tempPathFixture = tempPathFixture()
  private val projectFixture = projectFixture()
  private val pyProjectFixture = projectFixture.pyProjectFixture(tempPathFixture)
  private val interpreterFixture = pyEnvironmentFixture().pyUvVenvFixture(pyProjectFixture = pyProjectFixture, mode = UvMode.Pip())

  @Test // junit5-skill
  fun `a line removed from requirements txt moves its package to the undeclared group`(): Unit = timeoutRunBlocking(3.minutes) {
    val requirements = writeFile(REQUIREMENTS_TXT, "six\ntabulate\ncolorama\n")
    val toolWindow = toolWindowWithPackagesInstalled()
    assertThat(toolWindow.shownPackages()).isEqualTo(ShownPackages(declared = ALL_PACKAGES))

    edtWriteAction { VfsUtil.saveText(requirements, "six\ntabulate\n") }

    waitForShownPackages(toolWindow, ShownPackages(declared = setOf("six", "tabulate"), undeclared = setOf("colorama")))
  }

  @Test // junit5-skill
  fun `a line added to requirements txt takes its package out of the undeclared group`(): Unit = timeoutRunBlocking(3.minutes) {
    val requirements = writeFile(REQUIREMENTS_TXT, "six\ntabulate\n")
    val toolWindow = toolWindowWithPackagesInstalled()
    assertThat(toolWindow.shownPackages()).isEqualTo(ShownPackages(declared = setOf("six", "tabulate"), undeclared = setOf("colorama")))

    edtWriteAction { VfsUtil.saveText(requirements, "six\ntabulate\ncolorama\n") }

    waitForShownPackages(toolWindow, ShownPackages(declared = ALL_PACKAGES))
  }

  @Test // junit5-skill
  fun `a new requirements txt splits the packages into declared and undeclared`(): Unit = timeoutRunBlocking(3.minutes) {
    val toolWindow = toolWindowWithPackagesInstalled()
    assertThat(toolWindow.shownPackages()).isEqualTo(ShownPackages(declared = ALL_PACKAGES))

    writeFile(REQUIREMENTS_TXT, "six\ntabulate\n")

    waitForShownPackages(toolWindow, ShownPackages(declared = setOf("six", "tabulate"), undeclared = setOf("colorama")))
  }

  /** Installs [ALL_PACKAGES], then binds the tool window to the interpreter. The binding lists the packages once. */
  private suspend fun toolWindowWithPackagesInstalled(): PyPackagingToolWindowService {
    val interpreter = interpreterFixture.get()
    val manager = PythonPackageManager.forPythonInterpreter(interpreter) as UvPipPackageManager
    manager.installRequirements(writeFile("packages.txt", ALL_PACKAGES.joinToString("\n"))).getOrThrow()
    return PyPackagingToolWindowService.getInstance(projectFixture.get()).also { it.initForInterpreter(interpreter) }
  }

  /** Creates or overwrites [name] in the project directory through the VFS. */
  private suspend fun writeFile(name: String, text: String): VirtualFile {
    val baseDir = checkNotNull(VfsUtil.findFile(pyProjectFixture.get().baseDir, true))
    return edtWriteAction {
      (baseDir.findChild(name) ?: baseDir.createChildData(this, name)).also { VfsUtil.saveText(it, text) }
    }
  }

  private suspend fun waitForShownPackages(toolWindow: PyPackagingToolWindowService, expected: ShownPackages) {
    waitUntilAssertSucceeds("The tool window must follow requirements.txt without Reload Packages", timeout = 30.seconds) {
      assertThat(toolWindow.shownPackages()).isEqualTo(expected)
    }
  }

  /** The names of the rows that the tool window shows: the top-level packages, the undeclared group, and each other row. */
  private data class ShownPackages(
    val declared: Set<String>,
    val undeclared: Set<String> = emptySet(),
    val other: Set<String> = emptySet(),
  )

  private fun PyPackagingToolWindowService.shownPackages(): ShownPackages {
    val declared = mutableSetOf<String>()
    val undeclared = mutableSetOf<String>()
    val other = mutableSetOf<String>()
    for (row in findAllMatchingPackages("")) {
      when (row) {
        is InstalledPackage -> declared += row.name
        is UndeclaredPackagesGroup -> row.getRequirements().mapTo(undeclared) { it.name }
        is RequirementPackage, is WorkspaceMember, is DependencyGroupNode, is InstallablePackage,
        is ModuleDependencyDisplayablePackage, is LoadingNode,
          -> other += row.name
      }
    }
    return ShownPackages(declared, undeclared, other)
  }

  private companion object {
    const val REQUIREMENTS_TXT = "requirements.txt"
    val ALL_PACKAGES = setOf("six", "tabulate", "colorama")
  }
}
