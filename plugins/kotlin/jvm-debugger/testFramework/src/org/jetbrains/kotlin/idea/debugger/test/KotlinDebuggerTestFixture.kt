// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.debugger.test

import com.intellij.debugger.DebuggerManagerEx
import com.intellij.debugger.DebuggerTestFixture
import com.intellij.debugger.DebuggerTestOptions
import com.intellij.debugger.DefaultDebugEnvironment
import com.intellij.debugger.MockConfiguration
import com.intellij.debugger.debuggerTestFixture
import com.intellij.debugger.engine.ContextUtil
import com.intellij.debugger.engine.DebugProcessImpl
import com.intellij.debugger.engine.SuspendContextImpl
import com.intellij.debugger.engine.evaluation.EvaluateException
import com.intellij.debugger.engine.evaluation.EvaluationContextImpl
import com.intellij.debugger.impl.DebuggerContextImpl
import com.intellij.debugger.impl.DebuggerSession
import com.intellij.debugger.impl.DescriptorTestHelper
import com.intellij.debugger.impl.GenericDebuggerRunnerSettings
import com.intellij.debugger.settings.DebuggerSettings
import com.intellij.debugger.ui.impl.watch.StackFrameDescriptorImpl
import com.intellij.execution.ExecutionTestFixture
import com.intellij.execution.ExecutionTestOptions
import com.intellij.execution.OutputCheckerFactory
import com.intellij.execution.configurations.JavaParameters
import com.intellij.execution.configurations.RemoteConnection
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.process.ProcessOutputType
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.ide.highlighter.ModuleFileType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.invokeAndWaitIfNeeded
import com.intellij.openapi.application.runInEdt
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil.doWriteAction
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.roots.DependencyScope
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.libraries.ui.OrderRoot
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.pom.java.LanguageLevel
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiFile
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ThrowableRunnable
import com.intellij.util.containers.ContainerUtil
import com.intellij.util.containers.MultiMap
import com.sun.jdi.VirtualMachine
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.config.CompilerSettings
import org.jetbrains.kotlin.config.JvmClosureGenerationScheme
import org.jetbrains.kotlin.config.JvmDefaultMode
import org.jetbrains.kotlin.config.JvmTarget
import org.jetbrains.kotlin.config.LanguageFeature
import org.jetbrains.kotlin.config.LanguageVersion
import org.jetbrains.kotlin.fileClasses.JvmFileClassUtil
import org.jetbrains.kotlin.idea.artifacts.TestKotlinArtifacts
import org.jetbrains.kotlin.idea.base.codeInsight.KotlinMainFunctionDetector
import org.jetbrains.kotlin.idea.base.psi.classIdIfNonLocal
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinCommonCompilerArgumentsHolder
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinCompilerSettings
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinPluginLayout
import org.jetbrains.kotlin.idea.debugger.KotlinPositionManager
import org.jetbrains.kotlin.idea.debugger.core.stackFrame.InlineStackTraceCalculator
import org.jetbrains.kotlin.idea.debugger.core.stackFrame.KotlinStackFrame
import org.jetbrains.kotlin.idea.debugger.evaluate.KotlinEvaluator
import org.jetbrains.kotlin.idea.debugger.test.preference.DebuggerPreferenceKeys
import org.jetbrains.kotlin.idea.debugger.test.preference.DebuggerPreferences
import org.jetbrains.kotlin.idea.debugger.test.preference.OldValuesStorage
import org.jetbrains.kotlin.idea.debugger.test.preference.SettingsMutators
import org.jetbrains.kotlin.idea.debugger.test.preference.mutate
import org.jetbrains.kotlin.idea.debugger.test.util.BreakpointCreator
import org.jetbrains.kotlin.idea.debugger.test.util.KotlinOutputChecker
import org.jetbrains.kotlin.idea.debugger.test.util.LogPropagator
import org.jetbrains.kotlin.idea.debugger.test.util.render
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinTestUtils.assertEqualsToFile
import org.jetbrains.kotlin.idea.test.KotlinTestUtils.getTestDataFileName
import org.jetbrains.kotlin.idea.test.KotlinTestUtils.getTestsRoot
import org.jetbrains.kotlin.idea.test.PluginTestCaseBase
import org.jetbrains.kotlin.idea.test.addRoot
import org.jetbrains.kotlin.idea.test.createFacet
import org.jetbrains.kotlin.idea.util.sourceRoots
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtTreeVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject
import org.jetbrains.kotlin.test.TargetBackend
import org.jetbrains.kotlin.utils.closure
import org.junit.ComparisonFailure
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Assumptions.abort
import java.io.File
import java.nio.file.Path

private const val MULTI_MODULES = "multiModules"

/**
 * The hooks of the [KotlinDescriptorTestCase] subclasses, as values for [kotlinDebuggerTestFixture].
 * Each property replaces the override of the member with the same name.
 */
@TestOnly
class KotlinDebuggerTestOptions {
  var compileWithK2: Boolean = false
    private set

  var useInlineScopes: Boolean = false
    private set

  var lambdasGenerationScheme: JvmClosureGenerationScheme = JvmClosureGenerationScheme.CLASS
    private set

  /** The directive that marks a test data file as failing on K2. It replaces `getK2IgnoreDirective`. */
  var k2IgnoreDirective: String = IgnoreTests.DIRECTIVES.IGNORE_K2
    private set

  /** It replaces `createDebuggerTestCompilerFacility`. */
  var compilerFacility: (Module, TestFiles, JvmTarget, TestCompileConfiguration) -> DebuggerTestCompilerFacility =
    { module, files, jvmTarget, config -> DebuggerTestCompilerFacility(module.project, files, jvmTarget, config) }
    private set

  /** Prints more text after the location of each stop. It replaces `extraPrintContext`. */
  var extraPrintContext: (SuspendContextImpl) -> Unit = {}
    private set

  fun withCompileWithK2(value: Boolean): KotlinDebuggerTestOptions = apply { compileWithK2 = value }

  fun withUseInlineScopes(value: Boolean): KotlinDebuggerTestOptions = apply { useInlineScopes = value }

  fun withLambdasGenerationScheme(value: JvmClosureGenerationScheme): KotlinDebuggerTestOptions = apply { lambdasGenerationScheme = value }

  fun withK2IgnoreDirective(value: String): KotlinDebuggerTestOptions = apply { k2IgnoreDirective = value }

  fun withCompilerFacility(
    factory: (Module, TestFiles, JvmTarget, TestCompileConfiguration) -> DebuggerTestCompilerFacility,
  ): KotlinDebuggerTestOptions = apply { compilerFacility = factory }

  fun withExtraPrintContext(action: (SuspendContextImpl) -> Unit): KotlinDebuggerTestOptions = apply { extraPrintContext = action }
}

/**
 * Creates the JUnit 6 replacement of [KotlinDescriptorTestCase] and [KotlinDescriptorTestCaseWithStepping].
 *
 * Declare it as an instance field of a `@TestApplication` class. A generated test calls [KotlinDebuggerTestFixture.runTest].
 * The test data file comes from the `@TestMetadata` of the test method and of its class, as in JUnit 3.
 *
 * The setup is the setup of the JUnit 3 bases:
 * 1. A test data file with `IGNORE_FOR_K2_CODE` and [KotlinDebuggerTestOptions.compileWithK2] aborts the test, so the test is skipped.
 *    JUnit 3 reported such a test as passed.
 * 2. It creates the test app in a new temp directory, with the `src`, `commonSrc`, `scripts`, `libSrc` and `lib` directories.
 * 3. It creates a [debuggerTestFixture] on the test app with the full JDK. The fixture does not compile the test app.
 *    It does not log all commands, and it does not check that all breakpoints were hit.
 *    The main module gets the Kotlin runtime library and the test library.
 * 4. It creates a [DescriptorTestHelper], because the JUnit 3 base extends `DescriptorTestCase`.
 * 5. It attaches the compilation log of the evaluator to the output, and it calls [VmAttacher.setUp].
 *
 * The teardown runs in the reverse order:
 * 1. It calls [VmAttacher.tearDown].
 * 2. It resets the IDE compiler settings and the evaluator log.
 * 3. It reverts the settings from the test data.
 * 4. It removes the libraries, and it detaches the compilation log.
 *
 * The debuggee runs through [VmAttacher], as in JUnit 3. [VmAttacher.attachVirtualMachine] takes a [KotlinDescriptorTestCase].
 * So the fixture gives it a bridge object: a [KotlinDescriptorTestCase] that runs no test. Its project, name, test root disposable,
 * timeout and `attachVirtualMachine` are those of this fixture.
 *
 * Differences from JUnit 3:
 * - [DebuggerTestFixture] throws the exceptions of the `onBreakpoint` actions, for example an [AssertionError].
 *   `KotlinDescriptorTestCaseWithStepping.throwExceptionsIfAny` did not throw them.
 * - The `IGNORE_K2` directive covers the test body and the output check, not the setup and the teardown.
 *   So the fixture also ignores the logged errors of such a test.
 */
@TestOnly
fun kotlinDebuggerTestFixture(
  options: KotlinDebuggerTestOptions = KotlinDebuggerTestOptions(),
): TestFixture<KotlinDebuggerTestFixture> = testFixture("kotlinDebuggerTestFixture") { context ->
  val testClass = context.extensionContext.requiredTestClass
  val methodName = context.extensionContext.requiredTestMethod.name
  val testDataPath = getTestsRoot(testClass)
  val dataFile = File(testDataPath, getTestDataFileName(testClass, methodName) ?: (PlatformTestUtil.getTestName(methodName, false) + ".kt"))
  if (InTextDirectivesUtils.isIgnoredForK2Code(options.compileWithK2, dataFile)) {
    abort<Unit>("Test is skipped for K2 code")
  }

  val testAppDirectory = tempPathFixture(prefix = "debuggerTestSources").init().toFile().canonicalFile
  val directories = TestAppDirectories(testAppDirectory)
  val vmAttacher = VmAttacher.getInstance()
  val testName = PlatformTestUtil.getTestName(methodName, true)
  val expectedOutputFile = expectedOutputFile(options, vmAttacher, testDataPath, testName)
  val wholeFileContents = FileUtil.loadFile(dataFile, true)
  val logErrorsIgnored = isIgnoredOutput(expectedOutputFile) ||
                         InTextDirectivesUtils.areLogErrorsIgnored(dataFile) ||
                         InTextDirectivesUtils.isDirectiveDefined(wholeFileContents, options.k2IgnoreDirective)

  val execution = ExecutionTestOptions()
    .withTestProjectJdk { PluginTestCaseBase.fullJdk() }
    .withCompileProject(false)
    .withAreLogErrorsIgnored(logErrorsIgnored)
    .withSetUpProject { StandardFileSystems.local().refreshAndFindFileByPath(File(testAppDirectory, "data").absolutePath) }
    .withSetUpModule { attachLibraries(it, directories) }
  val debuggerOptions = DebuggerTestOptions()
    .withExecution(execution)
    .withLogAllCommands(false)
    .withAssertAllBreakpointsHit(false)
    .withCheckTestOutput(false)
  val outputChecker = OutputCheckerFactory { appPath, outputPath -> KotlinOutputChecker(testDataPath, appPath, outputPath, expectedOutputFile) }
  val debugger = debuggerTestFixture(testAppDirectory.absolutePath, outputChecker, debuggerOptions).init()
  val fixture = KotlinDebuggerTestFixture(
    debugger = debugger,
    descriptors = DescriptorTestHelper(debugger),
    options = options,
    vmAttacher = vmAttacher,
    methodName = methodName,
    dataFile = dataFile,
    expectedOutputFile = expectedOutputFile,
    directories = directories,
  )
  fixture.setUp()
  initialized(fixture) {}
}

private fun expectedOutputFile(options: KotlinDebuggerTestOptions, vmAttacher: VmAttacher, testDataPath: String, testName: String): File {
  val extensions = sequenceOf(
    ".scopes.out".takeIf { options.useInlineScopes },
    ".k2.out".takeIf { options.compileWithK2 },
    ".indy.out".takeIf { options.lambdasGenerationScheme == JvmClosureGenerationScheme.INDY },
    ".out",
  )
  return vmAttacher.getExpectedOutputFile(testDataPath, testName)
         ?: extensions.filterNotNull()
           .map { File(testDataPath, testName + it) }
           .run { firstOrNull(File::exists) ?: last() }
}

private fun isIgnoredOutput(expectedOutputFile: File): Boolean =
  expectedOutputFile.exists() && InTextDirectivesUtils.isIgnoredTarget(TargetBackend.JVM, expectedOutputFile)

internal class TestAppDirectories(val testApp: File) {
  val jvmSources: File = File(testApp, ExecutionTestFixture.SOURCES_DIRECTORY_NAME).apply { mkdirs() }
  val commonSources: File = File(testApp, COMMON_SOURCES_DIR).apply { mkdirs() }
  val scriptSources: File = File(testApp, SCRIPT_SOURCES_DIR).apply { mkdirs() }
  val librarySources: File = File(testApp, "libSrc").apply { mkdirs() }
  val libraryOutput: File = File(testApp, "lib").apply { mkdirs() }
}

private fun attachLibraries(module: Module, directories: TestAppDirectories) {
  runWriteAction {
    val model = ModuleRootManager.getInstance(module).modifiableModel
    try {
      attachLibrary(
        model, KOTLIN_LIBRARY_NAME,
        listOf(TestKotlinArtifacts.kotlinStdlib.toFile(), TestKotlinArtifacts.jetbrainsAnnotations.toFile()),
        listOf(TestKotlinArtifacts.kotlinStdlibSources.toFile(), TestKotlinArtifacts.kotlinStdlibCommonSources.toFile())
      )
      attachLibrary(model, TEST_LIBRARY_NAME, listOf(directories.libraryOutput), listOf(directories.librarySources))
    }
    finally {
      model.commit()
    }
  }
}

private fun attachLibrary(model: ModifiableRootModel, libraryName: String, classes: List<File>, sources: List<File>) {
  ConfigLibraryUtil.addLibrary(model, libraryName) {
    classes.forEach { addRoot(it, OrderRootType.CLASSES) }
    sources.forEach { addRoot(it, OrderRootType.SOURCES) }
  }
}

/**
 * The state and the helpers of a test that [kotlinDebuggerTestFixture] creates.
 * The members keep the names and the behavior of the members of [KotlinDescriptorTestCase] and [KotlinDescriptorTestCaseWithStepping].
 */
@TestOnly
class KotlinDebuggerTestFixture internal constructor(
  /** The debugger fixture of the test. */
  val debugger: DebuggerTestFixture,
  /** The descriptor log of `DescriptorTestCase`. */
  val descriptors: DescriptorTestHelper,
  private val options: KotlinDebuggerTestOptions,
  private val vmAttacher: VmAttacher,
  private val methodName: String,
  /** The test data file of the test. */
  val dataFile: File,
  private val expectedOutputFile: File,
  private val directories: TestAppDirectories,
) {
  private var context: ConfigurationContext? = null
  private var breakpointCreator: BreakpointCreator? = null
  private var logPropagator: LogPropagator? = null
  private var jvmSystemProperties: Map<String, String> = emptyMap()
  private var oldValues: OldValuesStorage? = null
  private val classPath = mutableListOf<String>()
  private val agents = mutableListOf<BazelDependencyLabel>()

  @Volatile
  private var myEvaluationContext: EvaluationContextImpl? = null

  @Volatile
  private var myDebuggerContext: DebuggerContextImpl? = null

  /** The source files of the test app after the compile. */
  lateinit var sourcesKtFiles: TestSourcesKtFiles
    private set

  /** `false` after the breakpoint creator set a `suspendPolicy` on a breakpoint. */
  val wasUsedOnlyDefaultSuspendPolicy: Boolean
    get() = breakpointCreator?.wasUsedOnlyDefaultSuspendPolicy ?: true

  /** The evaluation context of the last stop of [doOnBreakpoint]. */
  val evaluationContext: EvaluationContextImpl
    get() = myEvaluationContext!!

  /** The debugger context of the last stop of [doOnBreakpoint]. */
  val debuggerContext: DebuggerContextImpl
    get() = myDebuggerContext!!

  internal fun setUp() {
    KotlinEvaluator.LOG_COMPILATIONS = true
    logPropagator = LogPropagator(::systemLogger).apply { attach() }
    debugger.atDebuggerTearDown { logPropagator = null }
    debugger.atDebuggerTearDown { logPropagator?.detach() }
    debugger.atDebuggerTearDown { detachLibraries() }
    debugger.atDebuggerTearDown { oldValues = null }
    debugger.atDebuggerTearDown { invokeAndWaitIfNeeded { oldValues?.revertValues() } }
    debugger.atDebuggerTearDown { KotlinEvaluator.LOG_COMPILATIONS = false }
    debugger.atDebuggerTearDown { restoreIdeCompilerSettings() }

    vmAttacher.setUp()
    debugger.atDebuggerTearDown { vmAttacher.tearDown() }
  }

  /**
   * Runs the test of [testDataFilePath], as the generated JUnit 3 method and `KotlinDescriptorTestCase.runBare` did.
   *
   * It compiles the test app, creates the breakpoints and the debug process, and calls [doMultiFileTest], which queues the actions,
   * for example [doOnBreakpoint]. Then [DebuggerTestFixture.runTest] runs the debuggee, and the fixture compares the output with the
   * expected output file. The `IGNORE_BACKEND` and `IGNORE_K2` directives of the test data file apply to all of this.
   *
   * @param testClass the generated class. A relative [testDataFilePath] resolves against its `@TestRoot`.
   */
  fun runTest(testClass: Class<*>, testDataFilePath: String, doMultiFileTest: (TestFiles, DebuggerPreferences) -> Unit) {
    IgnoreTests.runTestIfNotDisabledByFileDirective(
      dataFile.toPath(),
      options.k2IgnoreDirective,
      directivePosition = IgnoreTests.DirectivePosition.LAST_LINE_IN_FILE
    ) {
      KotlinTestUtils.runTest({
        debugger.runTest(ThrowableRunnable { doTest(doMultiFileTest) })
        checkTestOutput()
      }, testClass, testDataFilePath)
    }
  }

  private fun doTest(doMultiFileTest: (TestFiles, DebuggerPreferences) -> Unit) {
    val wholeFileContents = FileUtil.loadFile(dataFile, true)

    val testFiles = createTestFiles(dataFile, wholeFileContents)
    configureProjectByTestFiles(testFiles)

    val preferences = DebuggerPreferences(debugger.project, wholeFileContents)
    configureRegistry(preferences)
    jvmSystemProperties = parseJvmSystemProperties(preferences)

    invokeAndWaitIfNeeded {
      oldValues = SettingsMutators.mutate(preferences)
    }

    val rawJvmTarget = preferences[DebuggerPreferenceKeys.JVM_TARGET]
    val jvmTarget = JvmTarget.fromString(rawJvmTarget) ?: error("Invalid JVM target value: $rawJvmTarget")

    val rawJvmDefaultMode = preferences[DebuggerPreferenceKeys.JVM_DEFAULT_MODE]
    val jvmDefaultMode =
      if (rawJvmDefaultMode == DebuggerPreferenceKeys.JVM_DEFAULT_MODE.defaultValue)
        null
      else
        JvmDefaultMode.fromStringOrNull(rawJvmDefaultMode) ?: error("Invalid JVM default mode value: $rawJvmDefaultMode")

    val languageVersion = chooseLanguageVersionForCompilation(options.compileWithK2)

    val enabledLanguageFeatures = preferences[DebuggerPreferenceKeys.ENABLED_LANGUAGE_FEATURE]
      .map { LanguageFeature.fromString(it) ?: error("Not found language feature $it") }

    val compileConfig = TestCompileConfiguration(
      options.lambdasGenerationScheme,
      languageVersion,
      enabledLanguageFeatures,
      options.useInlineScopes,
      jvmDefaultMode,
    )
    val mainClassName = if (context.let { it != null && it.filesByModules.size > 1 }) {
      compileTestProjectMultimodule(testFiles, jvmTarget, compileConfig, preferences)
    }
    else {
      compileTestProjectSimple(testFiles, jvmTarget, compileConfig, preferences)
    }

    breakpointCreator = BreakpointCreator(debugger.project, ::systemLogger, preferences)
      .apply { createAdditionalBreakpoints(wholeFileContents) }

    createLocalProcess(mainClassName)
    doMultiFileTest(testFiles, preferences)
  }

  private fun configureProjectByTestFiles(testFiles: List<TestFileWithModule>) {
    val newContext = ConfigurationContext(
      filesByModules = testFiles.groupBy(TestFileWithModule::module),
      dependsOnEdges = MultiMap.create(),
      workspaceModuleMap = mutableMapOf(),
    )
    context = newContext

    if (newContext.filesByModules.size <= 1) {
      return
    }

    for (debuggerTestModule in newContext.filesByModules.keys) {
      processDependencies(newContext, debuggerTestModule)
      createAndConfigureJvmModule(newContext, debuggerTestModule)
    }

    setUpExtraModuleDependencies(newContext)

    WriteAction.runAndWait<Throwable> {
      for (module in ModuleManager.getInstance(debugger.project).modules) {
        ModuleRootModificationUtil.setModuleSdk(module, debugger.execution.testProjectJdk)
      }
    }
  }

  private fun createAndConfigureJvmModule(context: ConfigurationContext, debuggerTestModule: DebuggerTestModule) {
    val project = debugger.project
    val moduleFile = Path.of(requireNotNull(project.basePath)).resolve(debuggerTestModule.name + ModuleFileType.DOT_DEFAULT_EXTENSION)
    val newWorkspaceModule = WriteAction.computeAndWait<Module, Throwable> {
      ModuleManager.getInstance(project).newModule(moduleFile, JavaModuleType.getModuleType().id)
    }
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    context.workspaceModuleMap[debuggerTestModule] = newWorkspaceModule

    val commonModuleSrcPath = testModuleSrcPath(debuggerTestModule)
    val commonModuleSrcDir = File(commonModuleSrcPath).also { it.mkdirs() }.refreshAndToVirtualFile()
                             ?: error("Can't find virtual file $commonModuleSrcPath for module ${debuggerTestModule.name}")

    doWriteAction {
      debugger.execution.setUpModuleRoots(newWorkspaceModule)
      IdeaTestUtil.setModuleLanguageLevel(newWorkspaceModule, LanguageLevel.JDK_1_8)
      PsiTestUtil.addSourceRoot(newWorkspaceModule, commonModuleSrcDir)
      newWorkspaceModule.createFacet(JvmPlatforms.jvm8, false)
      attachLibraries(newWorkspaceModule, directories)
    }
  }

  private fun testModuleSrcPath(debuggerTestModule: DebuggerTestModule): String =
    listOf(debugger.execution.testAppPath, MULTI_MODULES, debuggerTestModule.name).joinToString(File.separator)

  private fun processDependencies(context: ConfigurationContext, debuggerTestModule: DebuggerTestModule) {
    val allModuleNames = context.filesByModules.keys.map(DebuggerTestModule::name)
    for (name in debuggerTestModule.dependenciesSymbols) {
      val dependsOnModule = context.filesByModules.keys.find { it.name == name }
                            ?: error("Unknown module in depends on list. Known modules: $allModuleNames; found: $name for module ${debuggerTestModule.name}")
      context.dependsOnEdges.putValue(debuggerTestModule, dependsOnModule)
    }
  }

  private fun setUpExtraModuleDependencies(context: ConfigurationContext) {
    for ((module, directDependsOnModules) in context.dependsOnEdges.entrySet()) {
      directDependsOnModules.closure { context.dependsOnEdges[it] }.forEach { transitiveDependsOnDependency ->
        doWriteAction {
          ModuleRootModificationUtil.addDependency(
            context.workspaceModuleMap[module]!!,
            context.workspaceModuleMap[transitiveDependsOnDependency]!!,
            DependencyScope.COMPILE,
            false
          )
        }
      }
    }
  }

  private fun createCompilerFacility(testFiles: TestFiles, jvmTarget: JvmTarget, compileConfig: TestCompileConfiguration) =
    options.compilerFacility(debugger.module, testFiles, jvmTarget, compileConfig)

  private fun compileTestProjectSimple(
    testFiles: TestFiles,
    jvmTarget: JvmTarget,
    compileConfig: TestCompileConfiguration,
    preferences: DebuggerPreferences,
  ): String {
    val compilerFacility = createCompilerFacility(testFiles, jvmTarget, compileConfig)
    updateIdeCompilerSettingsForEvaluator(compileConfig.languageVersion, compileConfig.enabledLanguageFeatures,
                                          compilerFacility.getCompilerPlugins())
    compileLibraries(preferences, compilerFacility)

    compilerFacility.compileTestSourcesWithCli(
      debugger.module, directories.jvmSources, directories.commonSources, directories.scriptSources,
      File(debugger.execution.appOutputPath), directories.libraryOutput
    )
    sourcesKtFiles = compilerFacility.creatKtFiles(directories.jvmSources, directories.commonSources, directories.scriptSources)
    IndexingTestUtil.waitUntilIndexesAreReady(debugger.project)

    return getMainClassNameOrNull(sourcesKtFiles.jvmKtFiles) ?: error("Cannot find a 'main()' function")
  }

  private fun compileTestProjectMultimodule(
    testFiles: TestFiles,
    jvmTarget: JvmTarget,
    compileConfig: TestCompileConfiguration,
    preferences: DebuggerPreferences,
  ): String {
    val context = context!!
    val processed = mutableSetOf<DebuggerTestModule>()
    val debuggerTestModules = context.filesByModules.keys
    var mainClassName: String? = null
    var isFirstCompilation = true
    while (processed.size < debuggerTestModules.size) {
      for (debuggerTestModule in debuggerTestModules) {
        if (debuggerTestModule.dependencies.all(processed::contains)) {
          processed += debuggerTestModule
          val possibleMainClassName =
            compileTestModule(context, debuggerTestModule, testFiles, jvmTarget, compileConfig, preferences, isFirstCompilation)
          isFirstCompilation = false
          if (possibleMainClassName != null) {
            if (mainClassName != null) {
              error("More than one main class found: $mainClassName, $possibleMainClassName")
            }
            mainClassName = possibleMainClassName
          }
        }
      }
    }

    for (module in context.workspaceModuleMap.values) {
      for (root in module.sourceRoots) {
        root.refresh(false, true)
      }
    }
    IndexingTestUtil.waitUntilIndexesAreReady(debugger.project)

    return mainClassName ?: error("Cannot find a 'main()' function")
  }

  private fun compileTestModule(
    context: ConfigurationContext,
    debuggerTestModule: DebuggerTestModule,
    wholeTestFiles: TestFiles,
    jvmTarget: JvmTarget,
    compileConfig: TestCompileConfiguration,
    preferences: DebuggerPreferences,
    isFirstCompilation: Boolean,
  ): String? {
    val fileWithModules = context.filesByModules[debuggerTestModule] ?: error("Files for ${debuggerTestModule.name} not found")
    val module = context.workspaceModuleMap[debuggerTestModule] ?: error("Module ${debuggerTestModule.name} not found")
    val dependencies = context.dependsOnEdges[debuggerTestModule]

    val testFiles = TestFiles(wholeTestFiles.originalFile, wholeTestFiles.wholeFile, fileWithModules)
    val compilerFacility = createCompilerFacility(testFiles, jvmTarget, compileConfig)
    updateIdeCompilerSettingsForEvaluator(compileConfig.languageVersion, compileConfig.enabledLanguageFeatures,
                                          compilerFacility.getCompilerPlugins())
    if (isFirstCompilation) {
      compileLibraries(preferences, compilerFacility)
    }

    val jvmSrcDir = File(testModuleSrcPath(debuggerTestModule))
    compilerFacility.compileTestSourcesWithCli(
      module, jvmSrcDir, directories.commonSources, directories.scriptSources,
      getOutputDirectoryForModule(debuggerTestModule), directories.libraryOutput, dependencies.map(::getOutputDirectoryForModule)
    )
    val sourcesKtFilesForModule = compilerFacility.creatKtFiles(jvmSrcDir, directories.commonSources, directories.scriptSources)
    return getMainClassNameOrNull(sourcesKtFilesForModule.jvmKtFiles)
  }

  private fun getOutputDirectoryForModule(debuggerTestModule: DebuggerTestModule): File =
    debugger.execution.moduleOutputDir.resolve(MULTI_MODULES).resolve(debuggerTestModule.name).toFile()

  private fun compileLibraries(preferences: DebuggerPreferences, compilerFacility: DebuggerTestCompilerFacility) {
    for (library in preferences[DebuggerPreferenceKeys.ATTACH_LIBRARY]) {
      compilerFacility.compileExternalLibrary(library, directories.librarySources, directories.libraryOutput)
    }
    addDependenciesByLabels(
      compilerFacility,
      preferences[DebuggerPreferenceKeys.ATTACH_LIBRARY_BY_LABEL],
      preferences[DebuggerPreferenceKeys.ATTACH_JAVA_AGENT_BY_LABEL],
    )
    compilerFacility.compileLibrary(directories.librarySources, directories.libraryOutput)
  }

  /**
   * Attaches the libraries of the `ATTACH_LIBRARY_BY_LABEL` directives and the agents of the `ATTACH_JAVA_AGENT_BY_LABEL` directives.
   * The agents also go to the command line of the debuggee.
   */
  private fun addDependenciesByLabels(
    compilerFacility: DebuggerTestCompilerFacility,
    libraryLabels: List<String>,
    agentLabels: List<String>,
  ) {
    val dependencies = mutableListOf<OrderRoot>()
    for (libraryLabel in libraryLabels) {
      val descriptor = BazelDependencyLabel.fromString(libraryLabel)
      dependencies.add(TestKotlinArtifacts.loadDependency(descriptor.label, descriptor.type))
    }
    for (agentLabel in agentLabels) {
      val descriptor = BazelDependencyLabel.fromString(agentLabel)
      agents.add(descriptor)
      dependencies.add(TestKotlinArtifacts.loadDependency(descriptor.label, descriptor.type))
    }
    compilerFacility.addDependencies(dependencies.map { it.file.presentableUrl })
    runInEdtAndWait {
      ConfigLibraryUtil.addLibrary(debugger.module, "ARTIFACTS") {
        for (dependency in dependencies) {
          classPath.add(dependency.file.presentableUrl) // for sandbox jvm
          addRoot(dependency.file, dependency.type)
        }
      }
    }
  }

  private fun getMainClassNameOrNull(jvmKtFiles: List<KtFile>): String? {
    return runReadAction {
      val mainFunctionDetector = KotlinMainFunctionDetector.getInstance()
      val candidates = mutableListOf<ClassId>()
      for (file in jvmKtFiles) {
        file.accept(object : KtTreeVisitorVoid() {
          override fun visitNamedFunction(function: KtNamedFunction) {
            if (mainFunctionDetector.isMain(function)) {
              val candidate = when (val containingClass = function.containingClassOrObject) {
                null -> ClassId.topLevel(JvmFileClassUtil.getFileClassInfoNoResolve(file).facadeClassFqName)
                else -> containingClass.classIdIfNonLocal
              }
              ContainerUtil.addIfNotNull(candidates, candidate)
            }
          }
        })
      }

      when (candidates.size) {
        0 -> null
        1 -> {
          val candidate = candidates.single()
          val packagePrefix = if (candidate.packageFqName.isRoot) "" else candidate.packageFqName.asString() + "."
          packagePrefix + candidate.relativeClassName.asString().replace('.', '$')
        }
        else -> error("Multiple main functions found: " + candidates.joinToString())
      }
    }
  }

  private fun parseJvmSystemProperties(preferences: DebuggerPreferences): Map<String, String> {
    return preferences[DebuggerPreferenceKeys.JVM_SYSTEM_PROPERTY].associate { property ->
      val parts = property.split("=", limit = 2)
      require(parts.size == 2) { "JVM system properties should have form key=value" }
      parts[0] to parts[1]
    }
  }

  private fun configureRegistry(preferences: DebuggerPreferences) {
    val registrySettings = preferences[DebuggerPreferenceKeys.REGISTRY].associate { registrySetting ->
      val parts = registrySetting.split("=")
      require(parts.size == 2) { "Registry options should have form registry=value" }
      parts[0] to parts[1]
    }.filter {
      Registry.get(it.key).asString() != it.value
    }
    val backup = registrySettings.keys.associateWith { Registry.get(it).asString() }
    for (r in registrySettings) {
      Registry.get(r.key).setValue(r.value)
    }
    debugger.atDebuggerTearDown {
      for (r in backup) {
        Registry.get(r.key).setValue(r.value)
      }
    }
  }

  private fun createLocalProcess(className: String) {
    val session = createLocalProcess(createJavaParameters(className))
    debugger.debuggerSession = session
    debugger.createdDebugProcess = session.process
  }

  private fun createLocalProcess(javaParameters: JavaParameters): DebuggerSession {
    val project = debugger.project
    createBreakpoints(javaParameters.mainClass)
    val transport = DebuggerSettings.SOCKET_TRANSPORT
    DebuggerSettings.getInstance().transport = transport

    val debuggerRunnerSettings = GenericDebuggerRunnerSettings()
    debuggerRunnerSettings.setLocal(true)
    debuggerRunnerSettings.transport = transport
    debuggerRunnerSettings.debugPort = "0"

    val environment = ExecutionEnvironmentBuilder(project, DefaultDebugExecutor.getDebugExecutorInstance())
      .runnerSettings(debuggerRunnerSettings)
      .runProfile(MockConfiguration(project, debugger.module))
      .build()

    environment.putUserData(DefaultDebugEnvironment.DEBUGGER_TRACE_MODE, VirtualMachine.TRACE_NONE)
    val debuggerSession = vmAttacher.attachVirtualMachine(VmAttacherBridge(this), javaParameters, environment)

    debuggerSession.process.addProcessListener(object : ProcessListener {
      private val errorOutput = StringBuilder()

      override fun onTextAvailable(event: ProcessEvent, outputType: Key<*>) {
        if (ProcessOutputType.isStderr(outputType)) {
          errorOutput.append(event.text)
        }
      }

      override fun startNotified(event: ProcessEvent) {
        debugger.execution.print("Run Java\n", ProcessOutputTypes.SYSTEM)
        debugger.execution.print("Connected to the target VM\n", ProcessOutputTypes.SYSTEM)
      }

      override fun processTerminated(event: ProcessEvent) {
        debugger.execution.print("Disconnected from the target VM\n\n", ProcessOutputTypes.SYSTEM)
        debugger.execution.print("Process finished with exit code ${event.exitCode}\n", ProcessOutputTypes.SYSTEM)
        if (event.exitCode != 0) {
          debugger.execution.print(errorOutput.toString(), ProcessOutputTypes.STDERR)
        }
      }
    })

    val process = DebuggerManagerEx.getInstanceEx(project).getDebugProcess(debuggerSession.process.processHandler) as DebugProcessImpl?
    assertNotNull(process)
    return debuggerSession
  }

  private fun createBreakpoints(className: String) {
    val project = debugger.project
    val psiFile = runReadAction<PsiFile?> {
      JavaPsiFacade.getInstance(project).findClass(className, GlobalSearchScope.allScope(project))?.containingFile
      ?: debugger.findImplicitClass(className)?.containingFile
    } ?: fail("Class for breakpoint installation not found $className")
    val creator = breakpointCreator ?: error(BreakpointCreator::class.java.simpleName + " should be set")
    creator.createBreakpoints(psiFile)
  }

  /** The parameters that run [mainClass] of the test app with the Kotlin runtime and the test library. */
  fun createJavaParameters(mainClass: String?): JavaParameters {
    return debugger.execution.createJavaParameters(mainClass).apply {
      val context = context
      if (context != null) {
        for (debuggerTestModule in context.workspaceModuleMap.keys) {
          classPath.add(getOutputDirectoryForModule(debuggerTestModule))
        }
      }
      classPath.add(TestKotlinArtifacts.kotlinStdlib.toFile())
      classPath.add(directories.libraryOutput)
      for ((key, value) in jvmSystemProperties) {
        vmParametersList.addProperty(key, value)
      }
      for (entry in this@KotlinDebuggerTestFixture.classPath) {
        classPath.add(entry)
      }
      for (agent in agents) {
        val dependency = TestKotlinArtifacts.loadDependency(agent.label, agent.type)
        if (dependency.type == OrderRootType.CLASSES) {
          vmParametersList.add("-javaagent:${dependency.file.presentableUrl}")
        }
      }
    }
  }

  private fun updateIdeCompilerSettingsForEvaluator(
    languageVersion: LanguageVersion?,
    enabledLanguageFeatures: Collection<LanguageFeature>,
    compilerPlugins: List<String>,
  ) {
    val project = debugger.project
    if (languageVersion != null) {
      KotlinCommonCompilerArgumentsHolder.getInstance(project).update {
        this.languageVersion = languageVersion.versionString
      }
    }
    KotlinCommonCompilerArgumentsHolder.getInstance(project).update {
      this.pluginClasspaths = compilerPlugins.toTypedArray()
    }
    KotlinCompilerSettings.getInstance(project).update {
      this.additionalArguments = enabledLanguageFeatures.joinToString(" ") { "-XXLanguage:+${it.name}" }
    }
  }

  private fun restoreIdeCompilerSettings() = runInEdt {
    val project = debugger.project
    KotlinCommonCompilerArgumentsHolder.getInstance(project).update {
      this.languageVersion = KotlinPluginLayout.standaloneCompilerVersion.languageVersion.versionString
    }
    KotlinCompilerSettings.getInstance(project).update {
      this.additionalArguments = CompilerSettings.DEFAULT_ADDITIONAL_ARGUMENTS
    }
  }

  private fun detachLibraries() {
    runInEdtAndGet {
      ConfigLibraryUtil.removeLibrary(debugger.module, KOTLIN_LIBRARY_NAME)
      ConfigLibraryUtil.removeLibrary(debugger.module, TEST_LIBRARY_NAME)
    }
  }

  private fun checkTestOutput() {
    try {
      debugger.execution.checker.checkValid(debugger.execution.testProjectJdk)
    }
    catch (e: ComparisonFailure) {
      assertEqualsToFile(expectedOutputFile, e.actual)
    }
  }

  /** `true` when the expected output file has the `IGNORE_BACKEND: JVM` directive. */
  fun isTestIgnored(): Boolean = isIgnoredOutput(expectedOutputFile)

  private fun systemLogger(message: String) = println(message, ProcessOutputTypes.SYSTEM)

  /** Adds [s] and a line break as output of [outputType] to the output checker. */
  fun println(s: String, outputType: Key<*>) {
    debugger.println(s, outputType)
  }

  /** Adds [s] as output of [outputType] to the output checker. */
  fun print(s: String, outputType: Key<*>) {
    debugger.execution.print(s, outputType)
  }

  /** Prints the logged descriptors and resumes [context], as `DescriptorTestCase.resume` did. */
  fun resume(context: SuspendContextImpl) {
    debugger.resume(context)
  }

  /**
   * Queues [action] for the next stop. Before the action, it sets [evaluationContext] and [debuggerContext] and prints the location.
   * When the action throws an exception that is not an [AssertionError], it prints the stack trace and resumes.
   */
  fun doOnBreakpoint(action: SuspendContextImpl.() -> Unit) {
    debugger.onBreakpoint {
      try {
        initContexts(it)
        it.printKotlinContext()
        it.action()
      }
      catch (e: AssertionError) {
        throw e
      }
      catch (e: Throwable) {
        e.printStackTrace()
        resume(it)
      }
    }
  }

  private fun initContexts(suspendContext: SuspendContextImpl) {
    myEvaluationContext = createEvaluationContext(suspendContext)
    myDebuggerContext = debugger.createDebuggerContext(suspendContext)
  }

  private fun SuspendContextImpl.getFirstFrame(): KotlinStackFrame? {
    val frameProxy = frameProxy ?: return null
    val descriptor = StackFrameDescriptorImpl(frameProxy)
    val frames = if (myInProgress) {
      KotlinPositionManager(debugProcess).createStackFrames(descriptor)
    }
    else {
      InlineStackTraceCalculator.calculateInlineStackTrace(descriptor)
    }
    return frames?.firstOrNull() as? KotlinStackFrame
  }

  private fun createEvaluationContext(suspendContext: SuspendContextImpl): EvaluationContextImpl? {
    return try {
      val firstFrame = suspendContext.getFirstFrame()
      val proxy = firstFrame?.stackFrameProxy ?: suspendContext.frameProxy
      assertNotNull(proxy)
      EvaluationContextImpl(suspendContext, proxy, proxy?.thisObject())
    }
    catch (e: EvaluateException) {
      debugger.error(e)
    }
  }

  private fun SuspendContextImpl.printKotlinContext() {
    if (frameProxy == null) {
      println("Context thread is null", ProcessOutputTypes.SYSTEM)
      return
    }
    val position = ContextUtil.getSourcePosition(this)
    runReadActionBlocking {
      println(position?.render() ?: "null", ProcessOutputTypes.SYSTEM)
      options.extraPrintContext(this)
    }
  }

  private data class BazelDependencyLabel(val type: OrderRootType, val label: String) {
    companion object {
      fun fromString(text: String): BazelDependencyLabel {
        val result = Regex(KotlinDescriptorTestCaseWithStepping.BAZEL_DEPENDENCY_LABEL_REGEX).matchEntire(text)
                     ?: error("Unable to parse '$text' in // ATTACH_LABEL: specification")
        val (_, type: String, label: String) = result.groupValues
        return BazelDependencyLabel(if (type == "sources") OrderRootType.SOURCES else OrderRootType.CLASSES, label)
      }
    }
  }

  private class ConfigurationContext(
    val filesByModules: Map<DebuggerTestModule, List<TestFileWithModule>>,
    val dependsOnEdges: MultiMap<DebuggerTestModule, DebuggerTestModule>,
    val workspaceModuleMap: MutableMap<DebuggerTestModule, Module>,
  )

  /**
   * A [KotlinDescriptorTestCase] that runs no test. [VmAttacher.attachVirtualMachine] takes a [KotlinDescriptorTestCase],
   * and an attacher outside this repository implements it. The members that an attacher uses go to [fixture]:
   * the project, the name of the test method, the test root disposable, the timeout and [attachVirtualMachine].
   */
  private class VmAttacherBridge(private val fixture: KotlinDebuggerTestFixture) : KotlinDescriptorTestCase() {
    init {
      name = fixture.methodName
      myProject = fixture.debugger.project
      myModule = fixture.debugger.module
    }

    override fun getTestRootDisposable(): Disposable = fixture.debugger.disposable

    override fun setTimeout(timeoutMillis: Int) {
      fixture.debugger.execution.timeoutMillis = timeoutMillis
    }

    override fun attachVirtualMachine(
      state: RunProfileState,
      environment: ExecutionEnvironment,
      remoteConnection: RemoteConnection,
      pollConnection: Boolean,
    ): DebuggerSession = fixture.debugger.attachVirtualMachine(state, environment, remoteConnection, pollConnection)

    override fun doMultiFileTest(files: TestFiles, preferences: DebuggerPreferences) {
      throw UnsupportedOperationException("The bridge of kotlinDebuggerTestFixture runs no test")
    }
  }
}
