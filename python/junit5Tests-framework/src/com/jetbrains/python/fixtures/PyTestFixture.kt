// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("PyTestFixtures")

package com.jetbrains.python.fixtures

import com.google.common.collect.Lists
import com.intellij.application.options.CodeStyle
import com.intellij.find.findUsages.CustomUsageSearcher
import com.intellij.find.findUsages.FindUsagesOptions
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.writeAction
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.module.EmptyModuleType
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.VirtualFileVisitor
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.PsiReference
import com.intellij.psi.codeStyle.CodeStyleManager
import com.intellij.psi.codeStyle.CodeStyleSettings
import com.intellij.psi.codeStyle.CommonCodeStyleSettings
import com.intellij.psi.impl.PsiManagerEx
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.python.junit5Tests.framework.pyProjectFixture
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreterDetails
import com.intellij.python.sdk.backend.PythonInterpreterRegistry
import com.intellij.python.sdk.backend.classRoots
import com.intellij.python.sdk.backend.isInterpreterLibraryFlowEnabled
import com.intellij.python.sdk.backend.skeletonsPath
import com.intellij.python.sdk.backend.stdlibLibDirectory
import com.intellij.refactoring.RefactoringActionHandler
import com.intellij.testFramework.EdtTestUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.RunAll
import com.intellij.testFramework.TestApplicationManager
import com.intellij.testFramework.TestDataProvider
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.fixtures.IdeaProjectTestFixture
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.fixtures.impl.TempDirTestFixtureImpl
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.usages.Usage
import com.intellij.usages.rules.PsiElementUsage
import com.intellij.util.CommonProcessors.CollectProcessor
import com.jetbrains.python.PythonLanguage
import com.jetbrains.python.PythonTestUtil
import com.jetbrains.python.codeInsight.typing.PyTypeShed
import com.jetbrains.python.documentation.PyDocumentationSettings
import com.jetbrains.python.documentation.PythonDocumentationProvider
import com.jetbrains.python.documentation.docstrings.DocStringFormat
import com.jetbrains.python.junit5.framework.pyMockInterpreterFixture
import com.jetbrains.python.namespacePackages.PyNamespacePackagesService
import com.jetbrains.python.packaging.common.PythonPackage
import com.jetbrains.python.packaging.management.MockSdkPackageManagerProvider
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyTypedElement
import com.jetbrains.python.psi.PyUtil
import com.jetbrains.python.psi.impl.IntentionalUnstubbing
import com.jetbrains.python.psi.impl.PyFileImpl
import com.jetbrains.python.psi.impl.PythonLanguageLevelPusher
import com.jetbrains.python.psi.types.PyAnyType
import com.jetbrains.python.psi.types.TypeEvalContext
import com.jetbrains.python.sdk.internal.PYTHON_MODULE_ID
import com.jetbrains.python.tools.sdkTools.PythonMockSdk
import com.jetbrains.python.tools.sdkTools.deriveRootsForTests
import com.jetbrains.python.tools.sdkTools.writeAddedPathsForTests
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File
import java.io.IOException
import java.io.UncheckedIOException
import java.lang.reflect.Method
import java.nio.file.Path
import java.util.function.Consumer
import kotlin.io.path.createDirectories
import com.intellij.python.community.testFramework.fixme as pyFixme

private val LOG = logger<PyTestFixture>()

/**
 * Creates the opened project for the Python fixtures of a test class. Declare it in a static field, so that the tests of
 * the class share the project:
 *
 * ```java
 * private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
 * private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
 * private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);
 * ```
 *
 * The project gets the package manager of the mock SDKs before a module gets an interpreter, see
 * [MockSdkPackageManagerProvider.register].
 */
@TestOnly
fun pyTestProjectFixture(): TestFixture<Project> = testFixture("pyTestProjectFixture") {
  val project = projectFixture(openAfterCreation = true).init()
  // Before any package manager is built: a mock SDK cannot run, so its packages come from a test package manager.
  MockSdkPackageManagerProvider.register(project)
  initialized(project) {}
}

/**
 * Creates a Python module with a mock interpreter in the project of [pyTestProjectFixture]. Declare it in a static field,
 * so that the tests of the class share the module and the interpreter, as the light project of `PyTestCase` did.
 *
 * - The module directory is the content root and the source root of the module. It is a `src` directory in a new temp
 *   directory, as `temp:///src` of the light project, so a path from the parent of the source root stays `/src/...`.
 *   It is not the project directory.
 * - [languageLevel] selects the mock SDK, for example [LanguageLevel.PYTHON27] for `PyTestCase.ourPy2Descriptor`.
 * - [mockSdkName] names a mock SDK directory in the Python test data, for example `MockSdkWithBinaryModules`. It replaces
 *   [languageLevel].
 * - With `withInterpreter = false`, the module is an empty module with no interpreter, as in
 *   `LightProjectDescriptor.EMPTY_PROJECT_DESCRIPTOR`.
 * - [pythonBinary] gives the module a real interpreter of this binary in place of a mock SDK, see
 *   [addRealPythonInterpreterForTests]. It replaces [languageLevel] and [mockSdkName]. The teardown removes the
 *   interpreter from the Python project and from the registry.
 * - [configureModule] runs after the module is created and before it gets its interpreter, as
 *   `LightProjectDescriptor.configureModule`. For example, it adds a facet.
 * - [mockSdk] creates the mock SDK of the module, as `PyLightProjectDescriptor.createMockSdk`. It replaces
 *   [languageLevel] and [mockSdkName].
 *
 * The interpreter is set as in `PyLightProjectDescriptor`. With the interpreter library flow, the registry holds it.
 * With the legacy flow, the SDK table holds the SDK until the project closes, and `associatedModulePath` is set before
 * the SDK goes to the table (PY-93079). Then the fixture waits for `EvoPyProjectModel.awaitCurrentInterpreters()`.
 *
 * A test that changes the module, for example its roots or the facts of its interpreter, must undo the change, because
 * the next test of the class gets the same module. A class whose tests cannot undo a change uses a module fixture as an
 * instance property, so that each test gets a new module.
 */
@JvmOverloads
@TestOnly
fun TestFixture<Project>.pyTestModuleFixture(
  languageLevel: LanguageLevel = LanguageLevel.getLatest(),
  mockSdkName: String? = null,
  withInterpreter: Boolean = true,
  pythonBinary: Path? = null,
  configureModule: suspend (Module) -> Unit = {},
  mockSdk: (() -> Sdk)? = null,
): TestFixture<Module> {
  val projectFixture = this
  return testFixture("pyTestModuleFixture") {
    val project = projectFixture.init()
    val moduleTypeId = if (withInterpreter) PYTHON_MODULE_ID else EmptyModuleType.EMPTY_MODULE
    val moduleFixture = projectFixture.pySrcModuleFixture(moduleTypeId)
    val module = moduleFixture.init()
    configureModule(module)
    if (withInterpreter && pythonBinary != null) {
      projectFixture.pyRealInterpreterFixture(moduleFixture, pythonBinary).init()
    }
    else if (withInterpreter) {
      val sdkProvider = mockSdk ?: {
        if (mockSdkName == null) PythonMockSdk.create(languageLevel)
        else PythonMockSdk.create(PythonTestUtil.getTestDataPath() + "/" + mockSdkName)
      }
      if (isInterpreterLibraryFlowEnabled()) {
        projectFixture.pyMockInterpreterFixture(moduleFixture.pyProjectFixture(), sdkProvider).init()
      }
      else {
        withContext(Dispatchers.EDT) { addOwnedMockSdkForTests(module, sdkProvider()) }
      }
    }
    // Resolve reads the interpreter from the snapshot, so a test starts only when the snapshot holds the fixture SDK.
    awaitPythonInterpretersSuspending(project)
    initialized(module) {}
  }
}

/**
 * Makes an interpreter of the real [pythonBinary] the interpreter of the module of [moduleFixture]. The teardown removes
 * it from the Python project and from the registry, as `pyInterpreterFixture` does.
 */
private fun TestFixture<Project>.pyRealInterpreterFixture(moduleFixture: TestFixture<Module>, pythonBinary: Path): TestFixture<PythonInterpreter> {
  val projectFixture = this
  return testFixture("pyRealInterpreterFixture") {
    val project = projectFixture.init()
    val module = moduleFixture.init()
    // On macOS the temp directory is a symlink, and a canonical file of the environment is outside the allowed roots.
    VfsRootAccess.allowRootAccess(module, pythonBinary.parent.parent.toRealPath().toString())
    val interpreter = withContext(Dispatchers.IO) { addRealPythonInterpreterForTests(module, pythonBinary) }
    initialized(interpreter) {
      withContext(Dispatchers.IO) { setPythonInterpreterForTests(module, null) }
      PythonInterpreterRegistry.getInstance(project).remove(interpreter)
    }
  }
}

/** A module of [moduleTypeId] whose content root and source root is `src` in a new temp directory. */
private fun TestFixture<Project>.pySrcModuleFixture(moduleTypeId: String): TestFixture<Module> {
  val projectFixture = this
  return testFixture("pySrcModuleFixture") {
    val project = projectFixture.init()
    val directory = tempPathFixture().init()
    val sourceRoot = withContext(Dispatchers.IO) { directory.resolve("src").createDirectories() }
    val manager = ModuleManager.getInstance(project)
    // The module takes its name from the temp directory, so two modules of a class get two names.
    val module = edtWriteAction { manager.newModule(directory, moduleTypeId) }
    val sourceRootFile = withContext(Dispatchers.IO) {
      checkNotNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(sourceRoot)) { "No $sourceRoot in VFS" }
    }
    edtWriteAction {
      ModuleRootManager.getInstance(module).modifiableModel.apply {
        addContentEntry(sourceRootFile).addSourceFolder(sourceRootFile, false)
        commit()
      }
    }
    initialized(module) {
      edtWriteAction {
        if (!module.isDisposed) manager.disposeModule(module)
      }
    }
  }
}

/**
 * Selects the module of a test by the name of the test method, for a `PyTestCase` descriptor that read `getName()`.
 * [select] gets the test method name, for example `testUnicodePy3`, and returns one of the module fixtures of the class.
 * Declare each module fixture in a static field, and pass the result to [pyTestFixture].
 */
@TestOnly
fun pyModuleByTestNameFixture(select: (String) -> TestFixture<Module>): TestFixture<Module> = testFixture("pyModuleByTestNameFixture") { context ->
  initialized(select(context.extensionContext.requiredTestMethod.name).init()) {}
}

/**
 * Creates a [PyTestFixture] on the module of [moduleFixture], which comes from [pyTestModuleFixture]. Declare it as an
 * instance property, so that each test gets its own fixture. [testDataPath] replaces `PyTestCase.getTestDataPath()`.
 */
@JvmOverloads
@TestOnly
fun pyTestFixture(
  moduleFixture: TestFixture<Module>,
  testDataPath: String = PythonTestUtil.getTestDataPath(),
): TestFixture<PyTestFixture> = pyTestFixture("pyTestFixture", moduleFixture, testDataPath, ::PyTestFixture)

/**
 * Creates a fixture of the [PyTestFixture] chain on the module of [moduleFixture]. The factory of each sub-fixture calls
 * it, for example `pyInspectionFixture`. A sub-fixture of another module can call it with its own [create].
 *
 * The code-insight fixture has a test root disposable of its own test, not the disposable of the shared project, so a
 * registration such as `enableInspections` or `registerExtension` ends with the test. After the test, the fixture
 * deletes the files of the test from the module directory through the VFS, as the light project of JUnit 3 did.
 * Then it drops the PSI of the project on the EDT with `PsiManagerEx.cleanupForNextTest()`, as the JUnit 3 teardown did.
 */
@TestOnly
fun <T : PyTestFixture> pyTestFixture(
  debugString: String,
  moduleFixture: TestFixture<Module>,
  testDataPath: String,
  create: (CodeInsightTestFixture, String) -> T,
): TestFixture<T> = testFixture(debugString) { context ->
  val module = moduleFixture.init()
  val project = module.project
  val root = checkNotNull(ModuleRootManager.getInstance(module).contentRoots.singleOrNull()) { "Create the module with pyTestModuleFixture()" }
  val codeInsightFixture = CodeInsightTestFixtureImpl(PyTestProjectFixture(project, module), PyModuleRootTempDirFixture(root.toNioPath()))
  codeInsightFixture.testDataPath = testDataPath
  val testMethod = context.extensionContext.requiredTestMethod
  val result = create(codeInsightFixture, testMethod.name)
  result.setUpPy(isPyAnyTypeDisabled(testMethod, context.extensionContext.requiredTestClass))
  initialized(result) {
    try {
      result.tearDownPy()
    }
    finally {
      try {
        deleteChildren(root.toNioPath())
      }
      finally {
        withContext(Dispatchers.EDT) {
          PsiManagerEx.getInstanceEx(project).cleanupForNextTest()
        }
      }
    }
  }
}

private fun isPyAnyTypeDisabled(testMethod: Method, testClass: Class<*>): Boolean {
  if (testMethod.isAnnotationPresent(PyAnyTypeDisabled::class.java)) return true
  return generateSequence(testClass) { it.superclass }.any { it.isAnnotationPresent(PyAnyTypeDisabled::class.java) }
}

private suspend fun deleteChildren(root: Path) {
  val directory = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root) ?: return
  directory.refresh(false, true)
  writeAction {
    for (child in directory.children) {
      child.delete(PyTestFixture::class.java)
    }
  }
}

/** The project and the module of a [PyTestFixture], with a test root disposable that lives as long as one test. */
private class PyTestProjectFixture(private val project: Project, private val module: Module) : IdeaProjectTestFixture {
  private val testRootDisposable = Disposer.newDisposable("PyTestFixture test root")

  override fun getProject(): Project = project

  override fun getModule(): Module = module

  override fun getTestRootDisposable(): Disposable = testRootDisposable

  override fun setUp() {
    TestApplicationManager.getInstance().setDataProvider(TestDataProvider(project))
  }

  override fun tearDown() {
    try {
      Disposer.dispose(testRootDisposable)
    }
    finally {
      TestApplicationManager.getInstance().setDataProvider(null)
    }
  }
}

/** The module directory as the temp directory of the code-insight fixture. [pyTestFixture] deletes its files. */
private class PyModuleRootTempDirFixture(private val root: Path) : TempDirTestFixtureImpl() {
  override fun doCreateTempDirectory(): Path = root

  override fun deleteOnTearDown(): Boolean = false
}

/**
 * The JUnit 6 replacement of `PyTestCase`: the code-insight [fixture] of one test on the shared Python module of
 * [pyTestModuleFixture], with the helpers of `PyTestCase` as members. Create it with [pyTestFixture].
 *
 * The setup and the teardown are those of `PyTestCase`:
 * - After the setup, the fixture waits for the interpreters, and it enables the `python.type.any` registry key. The
 *   [PyAnyTypeDisabled] annotation on the test method or on a class of the test class chain disables the key.
 * - The teardown resets the namespace packages of the module, undoes the stubs of [enablePyiStubsForPackages] in reverse
 *   order, and clears the forced language level. Then it tears down [fixture], resets `IntentionalUnstubbing`, and resets
 *   the registry key.
 *
 * A test runs off the EDT. Each helper keeps the code of `PyTestCase`, so a helper that reads PSI needs a read action,
 * and a helper that changes an editor needs the EDT, as the test needs for the same call.
 */
@TestOnly
open class PyTestFixture(
  /** The code-insight fixture of the test, `myFixture` of `PyTestCase`. */
  val fixture: CodeInsightTestFixture,
  /** The name of the test method, `getName()` of `PyTestCase`. */
  val testMethodName: String,
) {
  /** The restores of the stubs that this test enabled, see [enablePyiStubsForPackages]. */
  private val stubRestores = mutableListOf<Runnable>()

  val project: Project get() = fixture.project

  val module: Module get() = fixture.module

  /** The disposable of the test. The teardown of [fixture] disposes it. */
  val testRootDisposable: Disposable get() = fixture.testRootDisposable

  /** The test data path of [fixture], see [pyTestFixture]. */
  val testDataPath: String get() = fixture.testDataPath

  /** `UsefulTestCase.getTestName`: the test method name without the `test` prefix. */
  fun getTestName(lowercaseFirstLetter: Boolean): String = PlatformTestUtil.getTestName(testMethodName, lowercaseFirstLetter)

  internal suspend fun setUpPy(pyAnyTypeDisabled: Boolean) {
    fixture.setUp()
    // Resolve reads the interpreter from the snapshot, so a test starts only when the snapshot holds the fixture SDK.
    awaitPythonInterpretersSuspending(project)
    // Enable Any/Unknown type support by default in all tests; opt out per method or class with @PyAnyTypeDisabled.
    Registry.get(PyAnyType.REGISTRY_KEY).setValue(!pyAnyTypeDisabled)
    setUp()
  }

  internal fun tearDownPy() {
    RunAll.runAll(
      { tearDown() },
      { PyNamespacePackagesService.getInstance(module).resetAllNamespacePackages() },
      {
        // The module keeps its interpreter, so the stubs of this test must not reach the next test.
        for (restore in stubRestores.asReversed()) restore.run()
        stubRestores.clear()
      },
      { setLanguageLevel(null) },
      { fixture.tearDown() },
      { IntentionalUnstubbing.resetForciblyUnstubbedFileSet() },
      { Registry.get(PyAnyType.REGISTRY_KEY).resetToDefault() },
    )
  }

  /** The setup of a sub-fixture, after the setup of `PyTestCase`. */
  protected open fun setUp() {}

  /** The teardown of a sub-fixture, before the teardown of `PyTestCase`. */
  protected open fun tearDown() {}

  fun assertProjectFilesNotParsed(currentFile: PsiFile) {
    assertRootNotParsed(currentFile, checkNotNull(fixture.tempDirFixture.getFile(".")), null)
  }

  fun assertProjectFilesNotParsed(context: TypeEvalContext) {
    assertRootNotParsed(checkNotNull(context.origin), checkNotNull(fixture.tempDirFixture.getFile(".")), context)
  }

  fun assertSdkRootsNotParsed(currentFile: PsiFile) {
    val interpreter = getPythonInterpreter()
    if (interpreter == null) {
      LOG.warn("The interpreter is null. assertSdkRootsNotParsed is skipped")
      return
    }
    for (root in interpreter.classRoots) {
      assertRootNotParsed(currentFile, root, null)
    }
  }

  private fun assertRootNotParsed(currentFile: PsiFile, root: VirtualFile, context: TypeEvalContext?) {
    // A walk of all PSI files under the root, so one read action holds the whole walk.
    ReadAction.runBlocking<RuntimeException> {
      for (file in VfsUtil.collectChildrenRecursively(root)) {
        val pyFile = PyUtil.`as`(fixture.psiManager.findFile(file), PyFile::class.java)
        if (pyFile != null && pyFile != currentFile && (context == null || !context.maySwitchToAST(pyFile))) {
          assertNotParsed(pyFile)
        }
      }
    }
  }

  /** Reformats the configured file. */
  fun reformatFile() {
    WriteCommandAction.runWriteCommandAction(null) {
      val file = fixture.file
      val textRange = file.textRange
      CodeStyleManager.getInstance(project).reformatText(file, textRange.startOffset, textRange.endOffset)
    }
  }

  fun runWithAdditionalFileInLibDir(relativePath: String, text: String, fileConsumer: Consumer<VirtualFile>) {
    val libDir = getPythonInterpreter()?.stdlibLibDirectory()
    if (libDir != null) {
      runWithAdditionalFileIn(relativePath, text, libDir, fileConsumer)
    }
    else {
      createAdditionalRootAndRunWithIt(module, "Lib") { root -> runWithAdditionalFileIn(relativePath, text, root, fileConsumer) }
    }
  }

  /**
   * Runs [fileConsumer] with a file in the skeletons directory of the interpreter: the one directory that the roots give
   * as the skeletons, see `PythonInterpreterRoots`. A missing directory is made first, and the roots follow.
   */
  fun runWithAdditionalFileInSkeletonDir(relativePath: String, text: String, fileConsumer: Consumer<VirtualFile>) {
    val interpreter = getPythonInterpreter()
    assertNotNull(interpreter)
    val skeletonsPath = interpreter!!.skeletonsPath
    assertNotNull(skeletonsPath)
    val skeletonsDir = WriteAction.computeAndWait<VirtualFile?, RuntimeException> {
      try {
        VfsUtil.createDirectoryIfMissing(skeletonsPath.toString())
      }
      catch (e: IOException) {
        throw UncheckedIOException(e)
      }
    }
    assertNotNull(skeletonsDir)
    deriveRootsForTests(project, interpreter)
    syncPythonInterpreterLibraries()
    IndexingTestUtil.waitUntilIndexesAreReadyInAllOpenedProjects()
    runWithAdditionalFileIn(relativePath, text, skeletonsDir!!, fileConsumer)
  }

  fun runWithAdditionalClassEntryInSdkRoots(directory: VirtualFile, runnable: Runnable) {
    runWithAdditionalRoot(module, directory) { runnable.run() }
  }

  fun runWithAdditionalClassEntryInSdkRoots(relativeTestDataPath: String, runnable: Runnable) {
    val absPath = "$testDataPath/$relativeTestDataPath"
    val testDataDir = StandardFileSystems.local().findFileByPath(absPath)
    assertNotNull(testDataDir, "Additional class entry directory '$absPath' not found")
    runWithAdditionalClassEntryInSdkRoots(testDataDir!!, runnable)
  }

  fun enableTestDataTypeshedStubsForPackages(vararg packageNames: String) {
    val absPath = "$testDataPath/resolve/typeshed/stubs"
    val sourceThirdPartyStubRoot = StandardFileSystems.local().refreshAndFindFileByPath(absPath)
    assertNotNull(sourceThirdPartyStubRoot, "Third-party typeshed root '$absPath' not found")

    val targetThirdPartyStubRoot = PyTypeShed.thirdPartyStubRoot
    assertNotNull(targetThirdPartyStubRoot, "Bundled third-party typeshed root not found")

    val copiedStubRoots = mutableListOf<VirtualFile>()
    WriteAction.runAndWait<IOException> {
      for (packageName in packageNames) {
        val sourceStubRoot = sourceThirdPartyStubRoot!!.findChild(packageName)
        assertNotNull(sourceStubRoot, "Stub package root for $packageName not found under $absPath")

        targetThirdPartyStubRoot!!.findChild(packageName)?.let { VfsTestUtil.deleteFile(it) }

        val targetStubRoot = VfsTestUtil.createDir(targetThirdPartyStubRoot, packageName)
        VfsUtil.copyDirectory(this, sourceStubRoot!!, targetStubRoot, null)
        copiedStubRoots.add(targetStubRoot)
      }
    }

    Disposer.register(testRootDisposable) {
      WriteAction.runAndWait<RuntimeException> { copiedStubRoots.forEach(VfsTestUtil::deleteFile) }
    }
    enablePyiStubsForPackages(*packageNames)
  }

  /** Adds the bundled stubs of [packageNames] to the interpreter of the module until the end of the test. */
  fun enablePyiStubsForPackages(vararg packageNames: String) {
    // Restored in the teardown while the module still has its interpreter.
    stubRestores.add(enablePyiStubs(module, *packageNames))
  }

  /** The interpreter of the Python project of the module, read from the snapshot. */
  fun getPythonInterpreter(): PythonInterpreter? = findPythonInterpreterForTests(module)

  fun findReferenceAt(pos: Int): PsiReference? = fixture.file.findReferenceAt(pos)

  /** The reference at the first occurrence of [signature] in the configured file. */
  fun findReferenceBySignature(signature: String): PsiReference? = findReferenceAt(findPosBySignature(signature))

  /** The offset of the first occurrence of [signature] in the document of the configured file, or -1. */
  fun findPosBySignature(signature: String): Int =
    checkNotNull(PsiDocumentManager.getInstance(project).getDocument(fixture.file)).text.indexOf(signature)

  /**
   * The elements that [element] navigates to, as Ctrl+Click does. With a `null` [element], the fixture uses
   * [CodeInsightTestFixture.getElementAtCaret].
   */
  fun getElementsToNavigate(element: PsiElement?): Set<PsiElement> {
    val result = HashSet<PsiElement>()
    val elementToProcess = element ?: fixture.elementAtCaret
    for (reference in elementToProcess.references) {
      reference.resolve()?.let { result.add(it) }
      if (reference is PsiPolyVariantReference) {
        for (resolveResult in reference.multiResolve(true)) {
          resolveResult.element?.let { result.add(it) }
        }
      }
    }
    return result
  }

  /** Deletes all children of [file] in a command. */
  fun clearFile(file: PsiFile) {
    CommandProcessor.getInstance().executeCommand(project, {
      WriteAction.run<RuntimeException> {
        for (element in file.children) {
          element.delete()
        }
      }
    }, null, null)
  }

  /**
   * Completes the caret with the first of [desiredVariants] that the lookup shows, when the lookup has more than one
   * item. The completion inserts a tab, so limit the line, for example with a comment.
   *
   * Example: `user.n<caret>.` gives `name` and `nose`. A call with `nose` gives `user.nose  `.
   */
  fun completeCaretWithMultipleVariants(vararg desiredVariants: String) {
    val lookupElements = fixture.completeBasic()
    val lookup = fixture.lookup
    if (lookupElements != null && lookupElements.size > 1) {
      // The lookup has more than one item, so the completion cannot insert one without a choice.
      for (element in lookupElements) {
        if (element.lookupString in desiredVariants) {
          lookup.currentItem = element
          fixture.completeBasicAllCarets('\t')
          return
        }
      }
    }
  }

  /** [completeCaretWithMultipleVariants] for each caret of the editor. */
  fun completeAllCaretsWithMultipleVariants(vararg desiredVariants: String) {
    val caretModel = fixture.editor.caretModel
    val originalOffsets = caretModel.allCarets.map { it.offset }
    caretModel.removeSecondaryCarets()
    // In reverse order: a completion moves the offsets of the next carets.
    for (offset in originalOffsets.asReversed()) {
      caretModel.moveToOffset(offset)
      completeCaretWithMultipleVariants(*desiredVariants)
    }
  }

  fun setLanguageLevel(languageLevel: LanguageLevel?) {
    PythonLanguageLevelPusher.setForcedLanguageLevel(project, languageLevel)
    IndexingTestUtil.waitUntilIndexesAreReady(project)
  }

  fun runWithLanguageLevel(languageLevel: LanguageLevel, runnable: Runnable) {
    setLanguageLevel(languageLevel)
    try {
      runnable.run()
    }
    finally {
      setLanguageLevel(null)
    }
  }

  fun runWithDocStringFormat(format: DocStringFormat, runnable: Runnable) {
    val settings = PyDocumentationSettings.getInstance(module)
    val oldFormat = settings.format
    settings.format = format
    try {
      runnable.run()
    }
    finally {
      settings.format = oldFormat
    }
  }

  fun runWithSourceRoots(sourceRoots: List<VirtualFile>, runnable: Runnable) {
    sourceRoots.forEach { PsiTestUtil.addSourceRoot(module, it) }
    try {
      runnable.run()
    }
    finally {
      sourceRoots.forEach { PsiTestUtil.removeSourceRoot(module, it) }
    }
  }

  /** The class [name] of the configured file. */
  fun getClassByName(name: String): PyClass =
    // findElementByText walks the PSI tree, which needs a read action off the EDT.
    ReadAction.computeBlocking<PyClass, RuntimeException> { fixture.findElementByText("class $name", PyClass::class.java) }

  /** See the static [moveByText]. */
  fun moveByText(testToFind: String) {
    moveByText(fixture, testToFind)
  }

  /**
   * Finds all usages of [element]. It works as [CodeInsightTestFixture.findUsages], but it also supports
   * [CustomUsageSearcher] and [ReferencesSearch].
   */
  fun findUsage(element: PsiElement): Collection<PsiElement?> {
    val result = mutableListOf<PsiElement?>()
    val usageCollector = CollectProcessor<Usage>()
    for (searcher in CustomUsageSearcher.EP_NAME.extensionList) {
      searcher.processElementUsages(element, usageCollector, FindUsagesOptions(project))
    }
    ReadAction.run<RuntimeException> {
      for (usage in usageCollector.results) {
        if (usage is PsiElementUsage) {
          result.add(usage.element)
        }
      }
    }
    for (reference in ReadAction.computeBlocking<Collection<PsiReference>, RuntimeException> { ReferencesSearch.search(element).findAll() }) {
      result.add(reference.element)
    }
    for (info in fixture.findUsages(element)) {
      result.add(info.element)
    }
    return result
  }

  /** Runs the refactoring of [handler] on the configured editor. */
  fun refactorUsingHandler(handler: RefactoringActionHandler) {
    val editor = fixture.editor
    assertInstanceOf(EditorEx::class.java, editor)
    handler.invoke(project, editor, fixture.file, (editor as EditorEx).dataContext)
  }

  /** Runs the editor action [action] at the caret in a command, see `IdeActions`. */
  fun pressButton(action: String) {
    CommandProcessor.getInstance().executeCommand(project, { fixture.performEditorAction(action) }, "", null)
  }

  fun getCommonCodeStyleSettings(): CommonCodeStyleSettings = getCodeStyleSettings().getCommonSettings(PythonLanguage.getInstance())

  fun getCodeStyleSettings(): CodeStyleSettings = CodeStyle.getSettings(project)

  fun getIndentOptions(): CommonCodeStyleSettings.IndentOptions = getCommonCodeStyleSettings().indentOptions!!

  /** The leaf PSI element at the caret of the configured file. It is not [CodeInsightTestFixture.getElementAtCaret]. */
  fun getElementAtCaret(): PsiElement {
    val file = fixture.file
    assertNotNull(file)
    // The caret and the PSI: both need a read action off the EDT.
    return ReadAction.computeBlocking<PsiElement, RuntimeException> { file.findElementAt(fixture.caretOffset)!! }
  }

  fun addExcludedRoot(rootPath: String) {
    val dir = fixture.findFileInTempDir(rootPath)
    val module = module
    assertNotNull(dir)
    PsiTestUtil.addExcludedRoot(module, dir)
    Disposer.register(fixture.projectDisposable) { PsiTestUtil.removeExcludedRoot(module, dir) }
  }

  fun <T> assertContainsInRelativeOrder(actual: Iterable<T>, vararg expected: T) {
    val actualList = Lists.newArrayList(actual)
    if (expected.isNotEmpty()) {
      var prev = expected[0]
      var prevIndex = actualList.indexOf(prev)
      assertTrue(prevIndex >= 0, "$prev is not found in $actualList")
      for (i in 1 until expected.size) {
        val next = expected[i]
        val nextIndex = actualList.indexOf(next)
        assertTrue(nextIndex >= 0, "$next is not found in $actualList")
        assertTrue(prevIndex < nextIndex, "$prev should precede $next in $actualList")
        prev = next
        prevIndex = nextIndex
      }
    }
  }

  companion object {
    @JvmStatic
    fun assertNotParsed(file: PsiFile) {
      if (IntentionalUnstubbing.getForciblyUnstubbedFiles().contains(file)) {
        return
      }
      assertInstanceOf(PyFileImpl::class.java, file)
      val virtualFile = file.virtualFile
      val path = virtualFile.path
      val name = virtualFile.name
      val errorMessage = "Operations should have been performed on stubs but caused file to be parsed: $path"
      val tip = "As a starting point for an investigation, a breakpoint can be set in " +
                "com.intellij.psi.impl.source.PsiFileImpl#loadTreeElement with a condition `getName().equals(\"$name\")`.\n" +
                "Then the stacktrace can be investigated to find the root cause."
      assertNull((file as PyFileImpl).treeElement, "$errorMessage\n$tip")
    }

    @JvmStatic
    fun getVirtualFileByName(fileName: String): VirtualFile? {
      val path = StandardFileSystems.local().findFileByPath(fileName.replace(File.separatorChar, '/')) ?: return null
      VfsUtilCore.visitChildrenRecursively(path, object : VirtualFileVisitor<Void>() {
        override fun visitFile(file: VirtualFile): Boolean {
          file.children
          return true
        }
      })
      path.refresh(false, true)
      return path
    }

    /**
     * Finds [testToFind] in the file of [fixture] and moves the caret to it.
     *
     * @throws AssertionError if no element is found
     */
    @JvmStatic
    fun moveByText(fixture: CodeInsightTestFixture, testToFind: String) {
      // findElementByText walks the PSI tree, which needs a read action off the EDT.
      val offset = ReadAction.computeBlocking<Int, RuntimeException> {
        val element = fixture.findElementByText(testToFind, PsiElement::class.java)
        assert(element != null) { "No element found by text: $testToFind" }
        element.textOffset
      }
      // The caret model accepts a move only on the EDT.
      EdtTestUtil.runInEdtAndWait<RuntimeException> { fixture.editor.caretModel.moveToOffset(offset) }
    }

    /** Adds the bundled stubs of [packageNames] to the interpreter of [module] until [parentDisposable] is disposed. */
    @JvmStatic
    fun enablePyiStubsForPackages(module: Module, parentDisposable: Disposable, vararg packageNames: String) {
      val restore = enablePyiStubs(module, *packageNames)
      Disposer.register(parentDisposable) { restore.run() }
    }

    /** Adds the bundled stubs of [packageNames] to the interpreter of [module], and returns the restore. */
    private fun enablePyiStubs(module: Module, vararg packageNames: String): Runnable =
      installPackagesWithBundledStubsForTests(module, packageNames.map { PythonPackage(it, "", false) })

    @JvmStatic
    fun assertType(expectedType: String, element: PyTypedElement, context: TypeEvalContext) {
      assertType("Failed in $context context", expectedType, element, context)
    }

    @JvmStatic
    fun assertType(message: String, expectedType: String, element: PyTypedElement, context: TypeEvalContext) {
      val actualType = ReadAction.computeBlocking<String, RuntimeException> {
        PythonDocumentationProvider.getTypeName(context.getType(element), context)
      }
      assertEquals(expectedType, actualType, message)
    }

    /** See [com.intellij.python.community.testFramework.fixme]. */
    @JvmStatic
    fun fixme(comment: String, expectedErrorClass: Class<out Throwable>, anticipatedMessage: String, test: Runnable) {
      pyFixme(comment, expectedErrorClass, anticipatedMessage, test)
    }

    @JvmStatic
    fun withNewAnyTypeEnabled(test: Runnable) {
      val key = Registry.get(PyAnyType.REGISTRY_KEY)
      val previousValue = key.asBoolean()
      try {
        key.setValue(true)
        test.run()
      }
      finally {
        key.setValue(previousValue)
      }
    }

    private fun runWithAdditionalFileIn(relativePath: String, text: String, dir: VirtualFile, fileConsumer: Consumer<VirtualFile>) {
      val file = VfsTestUtil.createFile(dir, relativePath, text)
      try {
        fileConsumer.accept(file)
      }
      finally {
        VfsTestUtil.deleteFile(file)
      }
    }

    /**
     * Runs [rootConsumer] with a new root that the user added to the interpreter of [module]. The root is in a temporary
     * directory: a path inside the owner directory of the interpreter is a source root of the module, and not a class root
     * of the interpreter, see `PythonInterpreterRoots`.
     */
    private fun createAdditionalRootAndRunWithIt(module: Module, rootRelativePath: String, rootConsumer: Consumer<VirtualFile>) {
      val parentDir = try {
        FileUtil.createTempDirectory("pyAdditionalRoot", null).toPath()
      }
      catch (e: IOException) {
        throw UncheckedIOException(e)
      }
      val parent = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(parentDir)
      assertNotNull(parent)
      val tempRoot = VfsTestUtil.createDir(parent!!, rootRelativePath)
      try {
        runWithAdditionalRoot(module, tempRoot, rootConsumer)
      }
      finally {
        VfsTestUtil.deleteFile(parent)
      }
    }

    /**
     * Runs [rootConsumer] while [root] is a class root of the interpreter of [module]: the user added it, see
     * [PythonInterpreterDetails.writeAddedPaths].
     */
    private fun runWithAdditionalRoot(module: Module, root: VirtualFile, rootConsumer: Consumer<VirtualFile>) {
      editAddedPaths(module) { paths -> root.toNioPath().let { if (!paths.contains(it)) paths.add(it) } }
      try {
        rootConsumer.accept(root)
      }
      finally {
        editAddedPaths(module) { paths -> paths.remove(root.toNioPath()) }
      }
    }

    private fun editAddedPaths(module: Module, edit: (MutableList<Path>) -> Unit) {
      val interpreter = findPythonInterpreterForTests(module)
      assertNotNull(interpreter)
      val details = PythonInterpreterDetails.getInstance(module.project)
      val paths = details.facts(interpreter!!).addedPaths.toMutableList()
      edit(paths)
      writeAddedPathsForTests(module.project, interpreter, paths)
      // Resolve reads the roots of the interpreter library, which follows the facts of the interpreter.
      syncPythonInterpreterLibraries()
      IndexingTestUtil.waitUntilIndexesAreReadyInAllOpenedProjects()
    }
  }
}
