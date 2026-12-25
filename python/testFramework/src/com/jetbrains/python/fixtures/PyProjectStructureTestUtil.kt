// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.fixtures

import com.intellij.openapi.application.WriteAction
import com.intellij.python.sdk.backend.languageLevel
import com.jetbrains.python.project.asPyProjectCandidate
import kotlin.time.Duration.Companion.minutes
import com.jetbrains.python.sdk.add.v2.PathHolder
import com.intellij.python.sdk.common.PyInterpreterRef
import com.intellij.python.sdk.backend.PythonInterpreterUpdater
import com.intellij.python.sdk.backend.pathEnvRef
import com.intellij.python.sdk.backend.PIP_MANAGER
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.python.pyproject.model.evolution.EvoPyProjectModel
import com.intellij.python.pyproject.model.evolution.PyInterpreterLibrarySync
import com.intellij.python.pyproject.model.evolution.findEvoPyProjectIfReady
import com.intellij.python.pyproject.model.evolution.setPythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreterRegistry
import com.intellij.python.sdk.backend.PythonInterpreterRoots
import com.intellij.python.sdk.backend.addMockPythonInterpreter
import com.intellij.python.sdk.backend.describeForTests
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.common.DEFAULT_TEST_TIMEOUT
import com.intellij.testFramework.concurrency.waitForPromiseAndPumpEdt
import com.jetbrains.python.packaging.common.PythonPackage
import com.jetbrains.python.packaging.management.PythonPackageManager
import com.jetbrains.python.packaging.management.PythonPackageStubs
import com.jetbrains.python.packaging.management.TestPythonPackageManager
import com.jetbrains.python.packaging.management.awaitDerivedRootsForTests
import com.jetbrains.python.packaging.utils.PyPackageCoroutine
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.impl.awaitPythonLanguageLevelsForTests
import com.jetbrains.python.psi.impl.describePythonLanguageLevelsForTests
import com.jetbrains.python.sdk.PythonSdkAdditionalData
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.annotations.TestOnly
import org.jetbrains.concurrency.asPromise
import org.junit.jupiter.api.Assertions
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.seconds

/**
 * Blocking [EvoPyProjectModel.awaitCurrentInterpreters], then [awaitDerivedRoots], then the push of the language levels
 * and the indexes: the test starts as a project does after its start. Pumps the EDT, so a test on the EDT can call it.
 *
 * A test with a real environment that it does not delete can turn off [awaitOutdatedPackages]: the check of the outdated
 * packages asks a package index, so its time has no limit.
 */
@TestOnly
@JvmOverloads
fun awaitPythonInterpreters(project: Project, awaitOutdatedPackages: Boolean = true) {
  // The report of a step that does not end. A completed job gives no value to its promise, so the report goes here.
  val report = AtomicReference<String?>()
  val job = PyPackageCoroutine.getScope(project).launch {
    report.set(awaitPythonInterpreterSteps(project, awaitOutdatedPackages))
  }
  job.asPromise().waitForPromiseAndPumpEdt(DEFAULT_TEST_TIMEOUT)
  report.get()?.let { throw AssertionError(it) }
  IndexingTestUtil.waitUntilIndexesAreReady(project)
}

/** The suspend form of [awaitPythonInterpreters], for a JUnit 5 fixture. It does not pump the EDT. */
@TestOnly
suspend fun awaitPythonInterpretersSuspending(project: Project) {
  awaitPythonInterpreterSteps(project, awaitOutdatedPackages = true)?.let { throw AssertionError(it) }
  IndexingTestUtil.suspendUntilIndexesAreReady(project)
}

/** The steps of [awaitPythonInterpreters]. Returns the report of a step that does not end, or `null`. */
private suspend fun awaitPythonInterpreterSteps(project: Project, awaitOutdatedPackages: Boolean): String? {
  var step = "the snapshot of the current interpreters"
  // Shorter than the wait of the caller, so a step that does not end gives this report, not a bare timeout.
  val done = withTimeoutOrNull(DEFAULT_TEST_TIMEOUT - 2.seconds) {
    EvoPyProjectModel.getInstance(project).awaitCurrentInterpreters()
    step = "the derived roots"
    awaitDerivedRootsForTests(project, awaitOutdatedPackages)
    step = "the push of the language levels"
    // A push of a new layout starts a dumb mode, so a test that starts before it can run in dumb mode.
    awaitPythonLanguageLevelsForTests(project)
  }
  return if (done == null) describeWait(project, step) else null
}

/** The report of a wait of [awaitPythonInterpreters] that did not end in [step]: the states that each step waits for. */
private fun describeWait(project: Project, step: String): String {
  val snapshot = EvoPyProjectModel.getInstance(project).snapshotOrNull()
  return listOf(
    "awaitPythonInterpreters: $step did not end",
    "snapshot: ${snapshot?.evoPyProjects?.map { "${it.pyProject.name} -> ${it.interpreter?.let { i -> "${i.ref} in ${i.ownerDir}" }} (entry ${it.entryKey})" }?.toList()}",
    PythonInterpreterRegistry.getInstance(project).describeForTests(),
    PythonInterpreterRoots.getInstance(project).describePendingForTests(),
    describePythonLanguageLevelsForTests(project),
  ).joinToString("\n")
}

/**
 * Blocking [awaitDerivedRootsForTests]: the derived roots of each interpreter follow its installed packages, such as
 * after an install of a test. Pumps the EDT, so a test on the EDT can call it.
 */
@TestOnly
fun awaitDerivedRoots(project: Project) {
  val job = PyPackageCoroutine.getScope(project).launch {
    withTimeout(DEFAULT_TEST_TIMEOUT) { awaitDerivedRootsForTests(project) }
  }
  job.asPromise().waitForPromiseAndPumpEdt(DEFAULT_TEST_TIMEOUT)
}

/**
 * Loads the declared packages of the interpreter of [module] again, and waits for the load. A dependency file that a test
 * adds after the first load is tracked by no load, so no file change loads it. The inspections read the snapshot of the
 * last load. Pumps the EDT.
 */
@TestOnly
fun loadDeclaredPackagesForTests(module: Module) {
  val interpreter = checkNotNull(findPythonInterpreterForTests(module)) { "No interpreter for ${module.name}" }
  val job = PyPackageCoroutine.getScope(module.project).launch {
    withTimeout(DEFAULT_TEST_TIMEOUT) {
      PythonPackageManager.forPythonInterpreter(interpreter).listDeclaredPackagesCached()
    }
  }
  job.asPromise().waitForPromiseAndPumpEdt(DEFAULT_TEST_TIMEOUT)
}

/**
 * The interpreter of the Python project on [module], read from the snapshot after [awaitPythonInterpreters]. For a test
 * that reads what the fixture set up, such as its class roots or its stdlib directory.
 */
@TestOnly
fun findPythonInterpreterForTests(module: Module): PythonInterpreter? {
  awaitPythonInterpreters(module.project)
  return runReadActionBlocking { module.findEvoPyProjectIfReady()?.interpreter }
}

/**
 * The language level of the interpreter of [module], see [findPythonInterpreterForTests]. It reads the recorded
 * version, so it also works for a mock interpreter, which has no binary to run.
 */
@TestOnly
fun findLanguageLevelForTests(module: Module): LanguageLevel {
  val interpreter = checkNotNull(findPythonInterpreterForTests(module)) { "No interpreter for ${module.name}" }
  return interpreter.languageLevel
}

/**
 * Sets [interpreter] as the interpreter of the Python project on [module], or removes it for `null`, and waits for the
 * snapshot. Pumps the EDT. The interpreter library entry is what names it, so a test that clears the module SDK through
 * the platform does not remove the interpreter.
 */
@TestOnly
fun setPythonInterpreterForTests(module: Module, interpreter: PythonInterpreter?) {
  val job = PyPackageCoroutine.getScope(module.project).launch {
    withTimeout(DEFAULT_TEST_TIMEOUT) {
      // A candidate: the interpreter makes the module a Python project, also in an IDE where its type does not.
      val pyProject = checkNotNull(module.asPyProjectCandidate()) { "${module.name} has no content root" }
      pyProject.setPythonInterpreter(interpreter).orThrow()
    }
  }
  job.asPromise().waitForPromiseAndPumpEdt(DEFAULT_TEST_TIMEOUT)
}

/**
 * Makes an interpreter of [sdk] the interpreter of the Python project on [module], and returns it. [sdk] is a mock SDK
 * or an SDK that the test made itself. The registry holds [sdk] itself, owned by that Python project, so a test that
 * edits the roots of [sdk] edits the SDK of the interpreter. In the interpreter library flow the SDK is in no SDK table.
 * Pumps the EDT, so a light fixture can call it while it sets up its project. Remove it with
 * [removeMockPythonInterpreterForTests].
 */
@TestOnly
fun addMockPythonInterpreterForTests(module: Module, sdk: Sdk): PythonInterpreter {
  var result: PythonInterpreter? = null
  val job = PyPackageCoroutine.getScope(module.project).launch {
    withTimeout(DEFAULT_TEST_TIMEOUT) {
      // A candidate: the interpreter makes the module a Python project, also in an IDE where its type does not.
      val pyProject = checkNotNull(module.asPyProjectCandidate()) { "${module.name} has no content root" }
      val interpreter = PythonInterpreterRegistry.getInstance(module.project).addMockPythonInterpreter(pyProject, sdk)
      result = pyProject.setPythonInterpreter(interpreter).orThrow()
    }
  }
  job.asPromise().waitForPromiseAndPumpEdt(DEFAULT_TEST_TIMEOUT)
  return checkNotNull(result) { "No interpreter for ${module.name}" }
}

/**
 * Removes [interpreter], which [addMockPythonInterpreterForTests] added, from the registry of its project, and waits for
 * the removal. It does nothing when the project is disposed. Pumps the EDT.
 */
@TestOnly
fun removeMockPythonInterpreterForTests(interpreter: PythonInterpreter) {
  val project = interpreter.project
  if (project.isDisposed) return
  val job = PyPackageCoroutine.getScope(project).launch {
    withTimeout(DEFAULT_TEST_TIMEOUT) {
      PythonInterpreterRegistry.getInstance(project).remove(interpreter)
    }
  }
  job.asPromise().waitForPromiseAndPumpEdt(DEFAULT_TEST_TIMEOUT)
}

/**
 * Makes an interpreter of the real [pythonBinary] the interpreter of the Python project on [module], and returns it. The
 * registry of the project holds it, owned by that Python project. It waits for the update of the interpreter, which also
 * generates its skeletons, and for the roots that its installed packages give, such as bundled stubs. Pumps the EDT, so
 * a light fixture can call it while it sets up its project.
 */
@TestOnly
fun addRealPythonInterpreterForTests(module: Module, pythonBinary: Path): PythonInterpreter {
  // The update runs the real interpreter and generates its skeletons, which is heavy IO.
  val timeout = 5.minutes
  var result: PythonInterpreter? = null
  val job = PyPackageCoroutine.getScope(module.project).launch {
    withTimeout(timeout) {
      // A candidate: the interpreter makes the module a Python project, also in an IDE where its type does not.
      val pyProject = checkNotNull(module.asPyProjectCandidate()) { "${module.name} has no content root" }
      val ref = PyInterpreterRef.native(PIP_MANAGER, pathEnvRef(PathHolder.Eel(pythonBinary), pyProject.baseDir))
      val built = PythonInterpreterRegistry.getInstance(module.project).build(pyProject, ref).orThrow()
      val interpreter = checkNotNull(pyProject.setPythonInterpreter(built).orThrow()) { "No interpreter for ${module.name}" }
      PythonInterpreterUpdater.getInstance(module.project).awaitUpdate(interpreter)
      awaitDerivedRootsForTests(module.project)
      result = interpreter
    }
  }
  job.asPromise().waitForPromiseAndPumpEdt(timeout)
  return checkNotNull(result) { "No interpreter for ${module.name}" }
}

/**
 * Adds the mock [sdk] to the SDK table until the project of [module] closes, and sets it on [module]. The content root of
 * [module] owns the SDK and is its working directory, as in a real project of the legacy flow. Call it on the EDT.
 */
@TestOnly
fun addOwnedMockSdkForTests(module: Module, sdk: Sdk) {
  val ownerDir = checkNotNull(ModuleRootManager.getInstance(module).contentRoots.firstOrNull()) { "No content root of ${module.name}" }.path
  WriteAction.run<RuntimeException> {
    val modificator = sdk.sdkModificator
    (modificator.sdkAdditionalData as? PythonSdkAdditionalData)?.let {
      it.associatedModulePath = ownerDir
      it.workingDirectory = Path.of(ownerDir)
    }
    modificator.commitChanges()
    ProjectJdkTable.getInstance().addJdk(sdk, module.project)
  }
  ModuleRootModificationUtil.setModuleSdk(module, sdk)
}

/**
 * Blocking [PyInterpreterLibrarySync.syncForTests] for every open project. Pumps the EDT. For a test that changes the
 * roots of an interpreter: the interpreter library of each module then holds them.
 */
@TestOnly
fun syncPythonInterpreterLibraries() {
  ProjectManager.getInstance().openProjects.forEach(::syncPythonInterpreterLibraries)
}

/** [syncPythonInterpreterLibraries] for [project] only, also a project that is not open, such as one of a project rule. */
@TestOnly
fun syncPythonInterpreterLibraries(project: Project) {
  val job = PyPackageCoroutine.getScope(project).launch {
    withTimeout(DEFAULT_TEST_TIMEOUT) {
      PyInterpreterLibrarySync.getInstance(project).syncForTests()
    }
  }
  job.asPromise().waitForPromiseAndPumpEdt(DEFAULT_TEST_TIMEOUT)
}

/**
 * Installs [packages] in the test manager of the interpreter of [module], next to the packages that it holds, and returns
 * the restore of the previous packages. The bundled stubs of each package then become class roots through the production
 * path, see [com.jetbrains.python.packaging.management.PythonPackageStubRoots]. Each package must have bundled stubs.
 */
@TestOnly
fun installPackagesWithBundledStubsForTests(module: Module, packages: List<PythonPackage>): Runnable {
  for (pythonPackage in packages) {
    Assertions.assertTrue(PythonPackageStubs.stubRootsOf(setOf(pythonPackage.name)).isNotEmpty(),
                          "Stub package root for ${pythonPackage.name} not found")
  }
  val interpreter = checkNotNull(findPythonInterpreterForTests(module)) { "No interpreter for ${module.name}" }
  val manager = PythonPackageManager.forPythonInterpreter(interpreter)
  check(manager is TestPythonPackageManager) {
    "The stubs follow the installed packages, which only the test manager of a mock SDK lets a test set: $manager"
  }
  val before = manager.listInstalledPackagesSnapshot()
  installPackagesForTests(module, manager, before + packages)
  return Runnable {
    if (!module.isDisposed) installPackagesForTests(module, manager, before)
  }
}

/**
 * Installs [packages] in [manager]. The install publishes `packagesChanged`, and the stub roots follow in the background.
 * The test goes on when the roots follow it, see [awaitDerivedRoots].
 */
private fun installPackagesForTests(module: Module, manager: TestPythonPackageManager, packages: List<PythonPackage>) {
  // First, so it follows the packages that the install publishes: a change that comes before it is there is lost.
  PythonInterpreterRoots.getInstance(module.project)
  val job = PyPackageCoroutine.getScope(module.project).launch {
    withTimeout(DEFAULT_TEST_TIMEOUT) { manager.installPackages(packages) }
  }
  job.asPromise().waitForPromiseAndPumpEdt(DEFAULT_TEST_TIMEOUT)
  // The wait on the EDT returns null for a job that failed, so the test would go on with the old packages.
  check(!job.isCancelled) { "The install of ${packages.map { it.name }} in ${module.name} failed or did not end in $DEFAULT_TEST_TIMEOUT" }
  awaitDerivedRoots(module.project)
  syncPythonInterpreterLibraries()
  IndexingTestUtil.waitUntilIndexesAreReadyInAllOpenedProjects()
}
