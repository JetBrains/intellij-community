// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.requirements

import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInspection.ex.InspectionProfileImpl
import com.intellij.idea.TestFor
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.application.EDT
import com.intellij.python.sdk.backend.PythonInterpreterDetails
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PyBundle
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.findPythonInterpreterForTests
import com.jetbrains.python.fixtures.pyDependencyFixture
import com.jetbrains.python.inspections.dependencies.DependenciesInspection
import com.jetbrains.python.packaging.common.PythonOutdatedPackage
import com.jetbrains.python.packaging.common.PythonPackage
import com.jetbrains.python.packaging.management.PythonPackageManager
import com.jetbrains.python.packaging.management.RequirementsProviderType
import com.jetbrains.python.packaging.management.TestPackageManagerProvider
import com.jetbrains.python.packaging.requirement.PyRequirementEnvMarkerType
import com.jetbrains.python.packaging.requirementsTxt.readDeclaredPackages
import com.jetbrains.python.getOrThrow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Light counterpart of [com.intellij.python.junit5Tests.env.packaging.DependenciesPsiProviderTest], which needs a real
 * interpreter and therefore never runs outside the environment tests: the package manager is mocked instead, so the
 * inspection's own branches are exercised by the ordinary test suite.
 */
@TestFor(issues = ["PY-91546"], classes = [DependenciesInspection::class])
@TestApplication
@Subsystems.PackagingRequirements
@Components.Inspection
@Layers.Functional
class DependenciesInspectionTest {
  private val py by pyDependencyFixture()

  @Test
  fun testNotInstalledRequirementIsReported(): Unit = timeoutRunBlocking {
    val highlights = highlight(TestPackageManagerProvider(), "mypy\n")

    val warning = highlights.single()
    assertEquals(HighlightSeverity.WARNING, warning.severity)
    assertEquals(PyBundle.message("INSP.dependencies.package.not.installed", "mypy"), warning.description)
    assertThat(intentionsAt("mypy")).contains(PyBundle.message("QFIX.NAME.install.requirement", "mypy"))
  }

  // Installing every missing requirement at once only makes sense when there is more than one of them.
  @Test
  fun testASingleNotInstalledRequirementIsNotOfferedTheInstallAllFix(): Unit = timeoutRunBlocking {
    highlight(TestPackageManagerProvider(), "mypy\n")

    assertThat(intentionsAt("mypy")).doesNotContain(PyBundle.message("QFIX.NAME.install.all.requirements"))
  }

  @Test
  fun testEveryNotInstalledRequirementIsReportedAndSharesTheInstallAllFix(): Unit = timeoutRunBlocking {
    val highlights = highlight(TestPackageManagerProvider(), "mypy\nruff\n")

    assertThat(highlights.map { it.description }).containsOnly(
      PyBundle.message("INSP.dependencies.package.not.installed", "mypy"),
      PyBundle.message("INSP.dependencies.package.not.installed", "ruff"),
    )
    for (name in listOf("mypy", "ruff")) {
      assertThat(intentionsAt(name)).contains(
        PyBundle.message("QFIX.NAME.install.requirement", name),
        PyBundle.message("QFIX.NAME.install.all.requirements"),
      )
    }
  }

  @Test
  fun testInstalledRequirementIsNotReported(): Unit = timeoutRunBlocking {
    val provider = TestPackageManagerProvider().withPackageInstalled(PythonPackage("mypy", "1.0", false))

    assertThat(highlight(provider, "mypy\n")).isEmpty()
  }

  @Test
  fun testOutdatedRequirementIsReported(): Unit = timeoutRunBlocking {
    val provider = TestPackageManagerProvider()
      .withPackageInstalled(PythonPackage("mypy", "1.0", false))
      .withOutdatedPackages(PythonOutdatedPackage("mypy", "1.0", "2.0"))

    val highlights = highlight(provider, "mypy\n")

    val warning = highlights.single()
    assertEquals(HighlightSeverity.WEAK_WARNING, warning.severity)
    assertEquals(PyBundle.message("python.sdk.inspection.message.version.outdated.latest", "mypy", "1.0", "2.0"),
                 warning.description)
    assertThat(intentionsAt("mypy")).contains(PyBundle.message("QFIX.NAME.update.requirement", "mypy"))
    assertThat(intentionsAt("mypy")).doesNotContain(PyBundle.message("QFIX.NAME.update.all.requirements"))
  }

  @Test
  fun testEveryOutdatedRequirementIsReportedAndSharesTheUpdateAllFix(): Unit = timeoutRunBlocking {
    val provider = TestPackageManagerProvider()
      .withPackageInstalled(PythonPackage("mypy", "1.0", false), PythonPackage("ruff", "0.1", false))
      .withOutdatedPackages(PythonOutdatedPackage("mypy", "1.0", "2.0"), PythonOutdatedPackage("ruff", "0.1", "0.9"))

    val highlights = highlight(provider, "mypy\nruff\n")

    assertThat(highlights).hasSize(2)
    for (name in listOf("mypy", "ruff")) {
      assertThat(intentionsAt(name)).contains(
        PyBundle.message("QFIX.NAME.update.requirement", name),
        PyBundle.message("QFIX.NAME.update.all.requirements"),
      )
    }
  }

  // The outdated snapshot is refreshed asynchronously, so it can still name a version that is already installed.
  @Test
  fun testARequirementAtTheLatestVersionIsNotReported(): Unit = timeoutRunBlocking {
    val provider = TestPackageManagerProvider()
      .withPackageInstalled(PythonPackage("mypy", "2.0", false))
      .withOutdatedPackages(PythonOutdatedPackage("mypy", "1.0", "2.0"))

    assertThat(highlight(provider, "mypy\n")).isEmpty()
  }

  // The version an installed package reports wins over the one recorded in the outdated snapshot.
  @Test
  fun testAnOutdatedRequirementIsReportedWithTheInstalledVersion(): Unit = timeoutRunBlocking {
    val provider = TestPackageManagerProvider()
      .withPackageInstalled(PythonPackage("mypy", "1.5", false))
      .withOutdatedPackages(PythonOutdatedPackage("mypy", "1.0", "2.0"))

    val highlights = highlight(provider, "mypy\n")

    assertEquals(PyBundle.message("python.sdk.inspection.message.version.outdated.latest", "mypy", "1.5", "2.0"),
                 highlights.single().description)
  }

  // A reload invalidates the declared-dependencies cache. The inspection stays available.
  @TestFor(issues = ["PY-93327"])
  @Test
  fun testAnOutdatedRequirementIsStillReportedAfterAPackageReload(): Unit = timeoutRunBlocking {
    val provider = TestPackageManagerProvider()
      .withPackageInstalled(PythonPackage("mypy", "1.0", false))
      .withOutdatedPackages(PythonOutdatedPackage("mypy", "1.0", "2.0"))
    highlight(provider, "mypy\n")

    reloadPackages()

    assertThat(py.fixture.doHighlighting().single().description)
      .isEqualTo(PyBundle.message("python.sdk.inspection.message.version.outdated.latest", "mypy", "1.0", "2.0"))
  }

  // The gate of the test above, asserted on its own. The installed-version hints read the same snapshot.
  @TestFor(issues = ["PY-93329"])
  @Test
  fun testTheDependencyFileIsStillTrackedAfterAPackageReload(): Unit = timeoutRunBlocking {
    highlight(TestPackageManagerProvider(), "mypy\n")
    val dependencyFile = py.fixture.file

    reloadPackages()

    assertThat(packageManager().tracksDependencyFile(dependencyFile)).isTrue()
  }

  @Test
  fun testEmptyFileIsReportedWithAnExportFix(): Unit = timeoutRunBlocking {
    val highlights = highlight(TestPackageManagerProvider(), "")

    val warning = highlights.single()
    assertEquals(HighlightSeverity.WARNING, warning.severity)
    assertEquals(PyPsiBundle.message("INSP.package.requirements.requirements.file.empty"), warning.description)
    assertThat(py.fixture.availableIntentions.map { it.text })
      .contains(PyPsiBundle.message("QFIX.add.imported.packages.to.requirements"))
  }

  @Test
  fun testAFileOfWhitespaceIsReportedAsEmpty(): Unit = timeoutRunBlocking {
    val highlights = highlight(TestPackageManagerProvider(), "\n  \n")

    assertEquals(PyPsiBundle.message("INSP.package.requirements.requirements.file.empty"), highlights.single().description)
  }

  // A requirement naming the project's own module is the module itself, not a package to install. The missing
  // requirement on the second line is there to show that the file is inspected at all.
  @Test
  fun testARequirementNamedAfterAProjectModuleIsNotReported(): Unit = timeoutRunBlocking {
    val highlights = highlight(TestPackageManagerProvider(), "${py.module.name}\nmypy\n")

    assertEquals(PyBundle.message("INSP.dependencies.package.not.installed", "mypy"), highlights.single().description)
  }

  // Only the dependency file the interpreter is associated with is inspected; a second requirements file is not.
  @Test
  fun testAnUntrackedRequirementsFileIsNotInspected(): Unit = timeoutRunBlocking {
    val provider = TestPackageManagerProvider().withPackageInstalled(PythonPackage("mypy", "1.0", false))

    val highlights = highlight(provider, "mypy\n",
                               otherFiles = mapOf("dev-requirements.txt" to "ruff\n"),
                               configuredFile = "dev-requirements.txt")

    assertThat(highlights).isEmpty()
  }

  /**
   * A requirement with extras is satisfied by the installed package of its name. The requirement without extras shows
   * that the file is inspected at all.
   */
  @TestFor(issues = ["PY-88127"])
  @Test
  fun testAPyProjectTomlRequirementWithExtrasIsSatisfiedByTheInstalledPackage(): Unit = timeoutRunBlocking {
    val provider = TestPackageManagerProvider().withPackageInstalled(PythonPackage("uvicorn", "0.35.0", false))

    val highlights = highlight(provider, """
      [project]
      dependencies = [
        "uvicorn[standard]>=0.35.0",
        "mypy",
      ]
    """.trimIndent(), providerType = RequirementsProviderType.PYPROJECT_TOML)

    // The requirement strings of pyproject.toml are injected fragments, which add highlights below the weak warning.
    assertThat(highlights.filter { it.severity >= HighlightSeverity.WEAK_WARNING }.map { it.description })
      .containsExactly(PyBundle.message("INSP.dependencies.package.not.installed", "mypy"))
  }

  /**
   * A requirement whose environment marker does not match the interpreter is not for it, as pip skips it. The
   * requirement on the second line shows that the file is inspected at all.
   */
  @TestFor(issues = ["PY-94737"])
  @Test
  fun testARequirementWhoseMarkerDoesNotMatchTheInterpreterIsNotReported(): Unit = timeoutRunBlocking {
    writeMarkers(mapOf(PyRequirementEnvMarkerType.SYS_PLATFORM to "win32"))

    val highlights = highlight(TestPackageManagerProvider(), "send2trash; sys_platform != 'win32'\nmypy\n")

    assertEquals(PyBundle.message("INSP.dependencies.package.not.installed", "mypy"), highlights.single().description)
  }

  @TestFor(issues = ["PY-94737"])
  @Test
  fun testARequirementWhoseMarkerMatchesTheInterpreterIsReported(): Unit = timeoutRunBlocking {
    writeMarkers(mapOf(PyRequirementEnvMarkerType.SYS_PLATFORM to "linux"))

    val highlights = highlight(TestPackageManagerProvider(), "send2trash; sys_platform != 'win32'\n")

    assertEquals(PyBundle.message("INSP.dependencies.package.not.installed", "send2trash"), highlights.single().description)
  }

  /**
   * The declared packages of a requirements file leave out a requirement whose marker does not match the interpreter.
   * The "Unsatisfied package requirements" inspection of a Python file reads them.
   */
  @TestFor(issues = ["PY-94737"])
  @Test
  fun testTheDeclaredPackagesLeaveOutARequirementWhoseMarkerDoesNotMatch(): Unit = timeoutRunBlocking {
    writeMarkers(mapOf(PyRequirementEnvMarkerType.SYS_PLATFORM to "win32"))
    val file = py.fixture.addFileToProject("declared.txt", "send2trash; sys_platform != 'win32'\nmypy\n").virtualFile
    val interpreter = checkNotNull(findPythonInterpreterForTests(py.module))

    val declared = RequirementsTxtFile(file).readDeclaredPackages(interpreter).getOrThrow()

    assertThat(declared.map { it.name }).containsExactly("mypy")
  }

  /** Gives the interpreter of the module [markers], as the probe of its facts does. */
  private suspend fun writeMarkers(markers: Map<PyRequirementEnvMarkerType, String>) {
    val interpreter = checkNotNull(findPythonInterpreterForTests(py.module))
    assertThat(PythonInterpreterDetails.getInstance(py.module.project).writeMarkers(interpreter, markers)).isTrue()
  }

  private fun packageManager(): PythonPackageManager =
    PythonPackageManager.forPythonInterpreter(findPythonInterpreterForTests(py.module)!!)

  /** The same reload a package operation and a background SDK update perform. */
  private suspend fun reloadPackages() {
    packageManager().reloadPackages()
  }

  private suspend fun intentionsAt(text: String): List<String> {
    withContext(Dispatchers.EDT) {
      py.fixture.editor.caretModel.moveToOffset(py.fixture.editor.document.text.indexOf(text))
    }
    return py.fixture.availableIntentions.map { it.text }
  }

  private suspend fun highlight(
    provider: TestPackageManagerProvider,
    requirements: String,
    otherFiles: Map<String, String> = emptyMap(),
    providerType: RequirementsProviderType = RequirementsProviderType.REQUIREMENTS_TXT,
    configuredFile: String = providerType.filename,
  ): List<HighlightInfo> {
    py.initTestPackageManager(provider)
    py.fixture.enableInspections(DependenciesInspection::class.java)
    py.fixture.addFileToProject(providerType.filename, requirements)
    otherFiles.forEach { (name, text) -> py.fixture.addFileToProject(name, text) }
    py.setDependencyRoot(providerType)
    withContext(Dispatchers.EDT) { py.fixture.configureFromTempProjectFile(configuredFile) }
    return py.fixture.doHighlighting()
  }

  @BeforeEach
  fun setUp() {
    InspectionProfileImpl.INIT_INSPECTIONS = true
  }

  @AfterEach
  fun tearDown() {
    InspectionProfileImpl.INIT_INSPECTIONS = false
  }
}
