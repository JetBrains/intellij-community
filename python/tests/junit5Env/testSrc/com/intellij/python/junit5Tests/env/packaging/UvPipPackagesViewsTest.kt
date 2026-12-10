// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.env.packaging

import com.intellij.idea.TestFor
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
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
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.registryKeyFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.UIUtil
import com.jetbrains.python.PyBundle
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.configuration.interpreter.PkgTreeRow
import com.jetbrains.python.configuration.interpreter.PyPackagesTreePane
import com.jetbrains.python.configuration.interpreter.rowFromTreeComponent
import com.jetbrains.python.getOrThrow
import com.jetbrains.python.packaging.PyPackageName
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
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.sdk.ModuleOrProject
import com.jetbrains.python.sdk.uv.UvMode
import com.jetbrains.python.sdk.uv.UvPipPackageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import javax.swing.tree.DefaultMutableTreeNode
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Each view of the packages of a uv environment in uv pip mode follows a change of `requirements.txt` without Reload
 * Packages (PY-94764). The views are the Python Packages tool window and the Dependencies pane of the interpreter settings.
 * Regression lock.
 *
 * The environment holds `six`, `tabulate` and `colorama`, and nothing else: `uv venv` installs no pip. Each test installs
 * them from `packages.txt`, a file that the manager does not track.
 *
 * A change of `requirements.txt` changes no installed package and no outdated package. So only the change of the declared
 * packages can update a view.
 */
@PyEnvTestCase
@Subsystems.Packaging
@Components.Uv
@Layers.Functional
@RequiresUv
@TestFor(issues = ["PY-94764"], classes = [PyPackagingToolWindowService::class, PyPackagesTreePane::class])
class UvPipPackagesViewsTest {
  // PyCharm turns the model on. Off, both views show a flat list with no undeclared group.
  private val pyProjectModelKey = registryKeyFixture("intellij.python.pyproject.model") { setValue("[off|on*|ask]") }
  private val tempPathFixture = tempPathFixture()
  private val projectFixture = projectFixture()
  private val pyProjectFixture = projectFixture.pyProjectFixture(tempPathFixture)
  private val interpreterFixture = pyEnvironmentFixture().pyUvVenvFixture(pyProjectFixture = pyProjectFixture, mode = UvMode.Pip())
  private val disposableFixture = disposableFixture()

  @ParameterizedTest // junit5-skill
  @EnumSource(PackagesView::class)
  fun `a line removed from requirements txt moves its package to the undeclared group`(view: PackagesView): Unit = timeoutRunBlocking(3.minutes) {
    val requirements = writeFile(REQUIREMENTS_TXT, "six\ntabulate\ncolorama\n")
    val shown = openWithPackagesInstalled(view)
    assertThat(shown.read()).isEqualTo(ShownPackages(declared = ALL_PACKAGES))

    edtWriteAction { VfsUtil.saveText(requirements, "six\ntabulate\n") }

    waitForShownPackages(shown, ShownPackages(declared = setOf("six", "tabulate"), undeclared = setOf("colorama")))
  }

  @ParameterizedTest // junit5-skill
  @EnumSource(PackagesView::class)
  fun `a line added to requirements txt takes its package out of the undeclared group`(view: PackagesView): Unit = timeoutRunBlocking(3.minutes) {
    val requirements = writeFile(REQUIREMENTS_TXT, "six\ntabulate\n")
    val shown = openWithPackagesInstalled(view)
    assertThat(shown.read()).isEqualTo(ShownPackages(declared = setOf("six", "tabulate"), undeclared = setOf("colorama")))

    edtWriteAction { VfsUtil.saveText(requirements, "six\ntabulate\ncolorama\n") }

    waitForShownPackages(shown, ShownPackages(declared = ALL_PACKAGES))
  }

  @ParameterizedTest // junit5-skill
  @EnumSource(PackagesView::class)
  fun `a new requirements txt splits the packages into declared and undeclared`(view: PackagesView): Unit = timeoutRunBlocking(3.minutes) {
    val shown = openWithPackagesInstalled(view)
    assertThat(shown.read()).isEqualTo(ShownPackages(declared = ALL_PACKAGES))

    writeFile(REQUIREMENTS_TXT, "six\ntabulate\n")

    waitForShownPackages(shown, ShownPackages(declared = setOf("six", "tabulate"), undeclared = setOf("colorama")))
  }

  /** Installs [ALL_PACKAGES], then opens [view] on the interpreter. The open lists the packages once. */
  private suspend fun openWithPackagesInstalled(view: PackagesView): ShownPackagesReader {
    val interpreter = interpreterFixture.get()
    val manager = PythonPackageManager.forPythonInterpreter(interpreter) as UvPipPackageManager
    manager.installRequirements(writeFile("packages.txt", ALL_PACKAGES.joinToString("\n"))).getOrThrow()
    return view.open(interpreter, pyProjectFixture.get(), disposableFixture.get())
  }

  /** Creates or overwrites [name] in the project directory through the VFS. */
  private suspend fun writeFile(name: String, text: String): VirtualFile {
    val baseDir = checkNotNull(VfsUtil.findFile(pyProjectFixture.get().baseDir, true))
    return edtWriteAction {
      (baseDir.findChild(name) ?: baseDir.createChildData(this, name)).also { VfsUtil.saveText(it, text) }
    }
  }

  private suspend fun waitForShownPackages(shown: ShownPackagesReader, expected: ShownPackages) {
    waitUntilAssertSucceeds("The view must follow requirements.txt without Reload Packages", timeout = 30.seconds) {
      assertThat(shown.read()).isEqualTo(expected)
    }
  }

  /** The names of the rows that a view shows: the top-level packages, the undeclared group, and each other row. */
  data class ShownPackages(
    val declared: Set<String>,
    val undeclared: Set<String> = emptySet(),
    val other: Set<String> = emptySet(),
  )

  fun interface ShownPackagesReader {
    suspend fun read(): ShownPackages
  }

  enum class PackagesView {
    TOOL_WINDOW {
      override suspend fun open(interpreter: PythonInterpreter, pyProject: PyProject, disposable: Disposable): ShownPackagesReader {
        val toolWindow = PyPackagingToolWindowService.getInstance(interpreter.project)
        toolWindow.initForInterpreter(interpreter)
        return ShownPackagesReader { toolWindow.shownPackages() }
      }
    },
    SETTINGS_PANE {
      override suspend fun open(interpreter: PythonInterpreter, pyProject: PyProject, disposable: Disposable): ShownPackagesReader {
        val pane = withContext(Dispatchers.EDT) {
          PyPackagesTreePane(ModuleOrProject.ModuleAndProject(pyProject), disposable, isMultiModuleProvider = { false })
            .also { it.setInterpreter(interpreter) }
        }
        pane.awaitPackagesShown()
        return ShownPackagesReader { withContext(Dispatchers.EDT) { pane.shownPackages() } }
      }
    };

    abstract suspend fun open(interpreter: PythonInterpreter, pyProject: PyProject, disposable: Disposable): ShownPackagesReader
  }

  private companion object {
    const val REQUIREMENTS_TXT = "requirements.txt"
    val ALL_PACKAGES = setOf("six", "tabulate", "colorama")

    fun PyPackagingToolWindowService.shownPackages(): ShownPackages {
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

    /** Reads the top-level rows of the tree of the pane. The pane names a group row by its label. */
    fun PyPackagesTreePane.shownPackages(): ShownPackages {
      val undeclaredGroupName = PyPackageName.from(PyBundle.message("python.toolwindow.packages.not.added.to", REQUIREMENTS_TXT)).name
      val root = checkNotNull(UIUtil.findComponentOfType(component, Tree::class.java)).model.root as DefaultMutableTreeNode
      val declared = mutableSetOf<String>()
      val undeclared = mutableSetOf<String>()
      val other = mutableSetOf<String>()
      for (child in root.children()) {
        when (val row = checkNotNull(rowFromTreeComponent(child))) {
          is PkgTreeRow.Package ->
            if (row.pkg.name.name == undeclaredGroupName) row.pkg.children.mapTo(undeclared) { it.name.name }
            else declared += row.pkg.name.name
          is PkgTreeRow.WorkspaceMember, is PkgTreeRow.ModuleDep -> other += row.pkg.name.name
        }
      }
      return ShownPackages(declared, undeclared, other)
    }
  }
}
