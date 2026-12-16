// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.testFramework.importing

import com.intellij.compiler.artifacts.ArtifactsTestUtil
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.execution.RunManagerEx
import com.intellij.execution.process.ProcessOutputType
import com.intellij.gradle.testFramework.GradleImportingTestVersions
import com.intellij.gradle.testFramework.annotations.TargetJavaVersion
import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.gradle.testFramework.jvm.JavaVersionRestriction
import com.intellij.gradle.testFramework.util.createGradleWrapper
import com.intellij.gradle.testFramework.util.getGradleDistributionJarPath
import com.intellij.gradle.testFramework.util.getGradleDistributionRoot
import com.intellij.gradle.testFramework.util.getLocalGradleDistributionRoot
import com.intellij.gradle.testFramework.util.validateGradleJar
import com.intellij.gradle.toolingExtension.util.GradleVersionUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.compiler.CompilerPaths
import com.intellij.openapi.externalSystem.importing.ImportSpec
import com.intellij.openapi.externalSystem.importing.ImportSpecBuilder
import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectSystemId
import com.intellij.openapi.externalSystem.model.project.ExternalSystemSourceType
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.model.settings.ExternalSystemExecutionSettings
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationListener
import com.intellij.openapi.externalSystem.service.execution.ProgressExecutionMode
import com.intellij.openapi.externalSystem.service.notification.ExternalSystemProgressNotificationManager
import com.intellij.openapi.externalSystem.service.project.ExternalProjectRefreshCallback
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.openapi.externalSystem.service.project.manage.ProjectDataManagerImpl
import com.intellij.openapi.externalSystem.service.remote.ExternalSystemProgressNotificationManagerImpl
import com.intellij.openapi.externalSystem.settings.ExternalSystemSettingsListener
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil
import com.intellij.openapi.externalSystem.util.environment.Environment
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.module.ModuleType
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.getExternalConfigurationDir
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.projectRoots.SdkType
import com.intellij.openapi.projectRoots.SimpleJavaSdkType
import com.intellij.openapi.projectRoots.impl.SdkConfigurationUtil
import com.intellij.openapi.roots.CompilerModuleExtension
import com.intellij.openapi.roots.ContentEntry
import com.intellij.openapi.roots.ContentFolder
import com.intellij.openapi.roots.DependencyScope
import com.intellij.openapi.roots.JavadocOrderRootType
import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.roots.ModuleOrderEntry
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModel
import com.intellij.openapi.roots.OrderEntry
import com.intellij.openapi.roots.OrderEnumerator
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.RootPolicy
import com.intellij.openapi.roots.SourceFolder
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.roots.ui.configuration.UnknownSdkResolver
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.util.Couple
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Pair
import com.intellij.openapi.util.Ref
import com.intellij.openapi.util.io.ByteArraySequence
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.io.FileUtilRt
import com.intellij.openapi.util.io.findOrCreateDirectory
import com.intellij.openapi.util.io.toCanonicalPath
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.util.text.Strings
import com.intellij.openapi.vfs.JarFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.findOrCreateDirectory
import com.intellij.openapi.vfs.findOrCreateFile
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.openapi.vfs.writeText
import com.intellij.packaging.artifacts.Artifact
import com.intellij.packaging.artifacts.ArtifactManager
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.externalSystem.testFramework.ExternalSystemImportingTestCase
import com.intellij.platform.externalSystem.testFramework.ExternalSystemTestObservation.waitForProjectActivity
import com.intellij.platform.externalSystem.testFramework.importData
import com.intellij.platform.externalSystem.testFramework.service.execution.ExternalSystemTestUnknownSdkResolver
import com.intellij.platform.externalSystem.testFramework.utils.module.ExternalSystemSourceRootAssertion
import com.intellij.platform.externalSystem.testFramework.utils.module.exType
import com.intellij.platform.testFramework.assertion.moduleAssertion.ContentRootAssertions
import com.intellij.platform.testFramework.assertion.moduleAssertion.ModuleAssertions
import com.intellij.platform.testFramework.assertion.moduleAssertion.SourceRootAssertions
import com.intellij.platform.testFramework.eelJava.EelTestUtil
import com.intellij.testFramework.CompilerBuildTestUtil
import com.intellij.testFramework.ExtensionTestUtil.maskExtensions
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.RunAll.Companion.runAll
import com.intellij.testFramework.buildArtifacts
import com.intellij.testFramework.common.ThreadLeakTracker
import com.intellij.testFramework.compileModules
import com.intellij.testFramework.fixtures.IdeaProjectTestFixture
import com.intellij.testFramework.fixtures.IdeaTestFixtureFactory
import com.intellij.testFramework.roots.ui.configuration.TestUnknownSdkResolver
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.testFramework.utils.io.deleteRecursively
import com.intellij.util.PathUtil
import com.intellij.util.SmartList
import com.intellij.util.containers.CollectionFactory
import com.intellij.util.io.TestFileSystemItem
import com.intellij.util.io.copyRecursively
import com.intellij.util.io.createDirectories
import com.intellij.util.io.createParentDirectories
import com.intellij.util.io.delete
import org.gradle.util.GradleVersion
import org.jetbrains.annotations.NonNls
import org.jetbrains.annotations.SystemIndependent
import org.jetbrains.jps.model.java.JavaResourceRootType
import org.jetbrains.jps.model.java.JavaSourceRootType
import org.jetbrains.jps.model.java.JdkVersionDetector
import org.jetbrains.jps.model.module.JpsModuleSourceRootType
import org.jetbrains.plugins.gradle.frameworkSupport.GradleDsl
import org.jetbrains.plugins.gradle.frameworkSupport.GradleDsl.Companion.buildScriptName
import org.jetbrains.plugins.gradle.frameworkSupport.GradleDsl.Companion.settingsScriptName
import org.jetbrains.plugins.gradle.frameworkSupport.settingsScript.GradleSettingScriptBuilder
import org.jetbrains.plugins.gradle.service.execution.GradleExternalTaskConfigurationType
import org.jetbrains.plugins.gradle.service.execution.GradleRunConfiguration
import org.jetbrains.plugins.gradle.service.execution.gradleUserHomeDir
import org.jetbrains.plugins.gradle.service.project.wizard.util.generateGradleWrapper
import org.jetbrains.plugins.gradle.settings.DistributionType
import org.jetbrains.plugins.gradle.settings.GradleProjectSettings
import org.jetbrains.plugins.gradle.settings.GradleSettings
import org.jetbrains.plugins.gradle.settings.GradleSystemSettings
import org.jetbrains.plugins.gradle.util.GradleConstants
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Assumptions
import java.io.File
import java.io.IOException
import java.lang.reflect.Method
import java.nio.charset.StandardCharsets
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.BiPredicate
import java.util.function.Consumer
import java.util.function.Predicate
import java.util.jar.Attributes
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import kotlin.io.path.createFile
import kotlin.io.path.exists
import kotlin.io.path.isSameFileAs
import kotlin.io.path.outputStream
import kotlin.io.path.walk

/**
 * The state and the helpers of one Gradle importing test. [gradleImportingFixture] creates it.
 *
 * It holds the members of the JUnit 4 chain `GradleImportingTestCase` -> `JavaExternalSystemImportingTestCase` ->
 * `ExternalSystemImportingTestCase` -> `NioExternalSystemTestCase`, which the subclasses use.
 * The members are blocking, as in the JUnit 4 base. Call them off the EDT.
 */
class GradleImportingTestFixture internal constructor(
  /** The Gradle version of the test, the parameter of the `@ParameterizedClass`. */
  val gradleVersion: String,
  /**
   * The hooks of the fixture. A dependent fixture can change the import hooks in its initializer, see [GradleImportingFixtureOptions].
   */
  val options: GradleImportingFixtureOptions,
  private val testClass: Class<*>?,
  private val testMethod: Method?,
) {

  private val removedSdks: MutableList<Sdk> = SmartList()
  private val testDisposable: Disposable = Disposer.newDisposable("GradleImportingTestFixture")
  private val executionOutputDisposable: Disposable = Disposer.newDisposable("GradleImportingTestFixture.executionOutput")
  private val deprecationError = Ref.create<Couple<String>?>()
  private val deprecationTextBuilder = StringBuilder()
  private var deprecationTextLineCount = 0

  private var projectSettings: GradleProjectSettings? = null
  private var gradleDistributionRoot: Path? = null
  private var originalGradleUserHome: Path? = null
  private var heavyTestFixture: IdeaProjectTestFixture? = null
  private var projectOrNull: Project? = null
  private var projectRootOrNull: VirtualFile? = null
  private var testDirOrNull: Path? = null
  private var projectConfigOrNull: VirtualFile? = null
  private var isTornDown = false

  /**
   * The test root disposable. It replaces `UsefulTestCase.getTestRootDisposable()`.
   * The teardown disposes it after the project is closed, as `UsefulTestCase.tearDown` did.
   */
  val testRootDisposable: Disposable = Disposer.newDisposable("GradleImportingTestFixture.testRootDisposable")

  /** The handler of a failed import. A test can replace it, for example for one import. */
  var importFailureHandler: GradleImportFailureHandler = options.importFailureHandler ?: DEFAULT_IMPORT_FAILURE_HANDLER

  /** Replaces the `useProjectTaskManager` field of `JavaExternalSystemImportingTestCase`. */
  var useProjectTaskManager: Boolean = false

  /** The Java method name of the test, or an empty string. It replaces the JUnit 4 `TestName` rule. */
  val methodName: String get() = testMethod?.name ?: ""

  /** Replaces `UsefulTestCase.getTestName(boolean)`. */
  fun getTestName(lowercaseFirstLetter: Boolean): String = PlatformTestUtil.getTestName(methodName, lowercaseFirstLetter)

  val currentGradleVersion: GradleVersion get() = GradleVersion.version(gradleVersion)

  val currentGradleBaseVersion: GradleVersion get() = GradleVersion.version(gradleVersion).baseVersion

  var gradleJdkHome: String? = null
    private set

  val gradleJvmInfo: JdkVersionDetector.JdkVersionInfo
    get() = JdkVersionDetector.getInstance().detectJdkVersionInfo(gradleJdkHome!!)!!

  val isWarningsAllowed: Boolean get() = options.isWarningsAllowed.test(currentGradleVersion)

  val gradleUserHome: Path
    get() {
      val serviceDirectory = GradleSettings.getInstance(project).serviceDirectoryPath
      return if (serviceDirectory != null) Path.of(serviceDirectory) else gradleUserHomeDir(Path.of(projectPath).getEelDescriptor())
    }

  /** The restriction of the Gradle JDK. It replaces the JUnit 4 `TargetJavaVersionWatcher`. */
  val javaVersionRestriction: JavaVersionRestriction
    get() {
      val targetJavaVersion = testMethod?.getAnnotation(TargetJavaVersion::class.java)
      return if (targetJavaVersion != null) JavaVersionRestriction.javaRestrictionOf(targetJavaVersion.value) else JavaVersionRestriction.DEFAULT
    }

  val project: Project get() = projectOrNull!!

  /** The heavy project fixture. It replaces `myTestFixture`. */
  val testFixture: IdeaProjectTestFixture get() = heavyTestFixture!!

  /** The project root `<project base path>/project`. It replaces `myProjectRoot`. */
  var projectRoot: VirtualFile
    get() = projectRootOrNull!!
    set(value) {
      projectRootOrNull = value
    }

  val projectPath: String get() = projectRoot.path

  val projectNioPath: Path get() = projectRoot.toNioPath()

  /** The base path of the project, the parent of [projectRoot]. It replaces `myTestDir`. */
  val testDir: Path get() = testDirOrNull!!

  /** The last build script of [createProjectConfig]. It replaces `myProjectConfig`. */
  val projectConfig: VirtualFile get() = projectConfigOrNull!!

  val currentExternalProjectSettings: GradleProjectSettings get() = projectSettings!!

  val externalSystemId: ProjectSystemId get() = GradleConstants.SYSTEM_ID

  val externalSystemConfigFileName: String get() = options.externalSystemConfigFileName

  // ---------------------------------------------------------------------------------------------------------------------------------
  // Lifecycle: the order of GradleImportingTestCase.setUp and tearDown
  // ---------------------------------------------------------------------------------------------------------------------------------

  internal fun setUp() {
    options.beforeSetUp.run()
    assumeGradleVersion()

    projectSettings = GradleProjectSettings().withQualifiedModuleNames()
    try {
      setUpExternalSystemTestCase()
      ExternalSystemImportingTestCase.installExecutionOutputPrinter(executionOutputDisposable)

      WriteAction.runAndWait<RuntimeException> {
        configureJdkTable()
      }
      System.setProperty(ExternalSystemExecutionSettings.REMOTE_PROCESS_IDLE_TTL_IN_MS_KEY, GRADLE_DAEMON_TTL_MS.toString())
      setUpGradleVmOptions()

      maskExtensions(UnknownSdkResolver.EP_NAME, listOf(ExternalSystemTestUnknownSdkResolver), testDisposable)
      setRegistryPropertyForTest("unknown.sdk.auto", "false")
      ExternalSystemTestUnknownSdkResolver.unknownSdkFixMode = TestUnknownSdkResolver.TestUnknownSdkFixMode.REAL_LOCAL_FIX

      if (options.installGradleJvmConfigurator) {
        installGradleJvmConfigurator()
      }
      installExecutionDeprecationChecker()
      originalGradleUserHome = gradleUserHome
      ignoreGradleLongRunningThreads()
    }
    catch (e: Throwable) {
      try {
        tearDown()
      }
      catch (t: Throwable) {
        e.addSuppressed(t)
      }
      throw e
    }
  }

  private fun assumeGradleVersion() {
    val custom = options.assumeGradleVersion
    if (custom != null) {
      custom.accept(gradleVersion)
      return
    }
    val targetVersions = testMethod?.getAnnotation(TargetVersions::class.java)
                         ?: testClass?.getAnnotation(TargetVersions::class.java)
    Assumptions.assumeTrue(GradleImportingTestVersions.isTargetVersion(gradleVersion, targetVersions)) {
      "Expected: ${GradleImportingTestVersions.describeTargetVersions(targetVersions)} but: was \"$gradleVersion\""
    }
  }

  /** The setUp of NioExternalSystemTestCase, with the setUpInWriteAction of GradleImportingTestCase. */
  private fun setUpExternalSystemTestCase() {
    val fixture = IdeaTestFixtureFactory.getFixtureFactory()
      .createFixtureBuilder("test", options.useDirectoryBasedStorageFormat)
      .fixture
    heavyTestFixture = fixture
    fixture.setUp()
    projectOrNull = fixture.project
    testDirOrNull = Path.of(project.basePath!!)

    runInEdtAndWait {
      ApplicationManager.getApplication().runWriteAction {
        try {
          setUpInWriteAction()
        }
        catch (e: Throwable) {
          rethrowControlFlowException(e)
          throw RuntimeException(e)
        }
      }
    }

    val allowedRoots = ArrayList<String>()
    collectAllowedRoots(allowedRoots)
    if (allowedRoots.isNotEmpty()) {
      VfsRootAccess.allowRootAccess(fixture.testRootDisposable, *allowedRoots.toTypedArray())
    }
  }

  private fun setUpInWriteAction() {
    val projectRootPath = testDir.resolve("project")
    if (!projectRootPath.exists()) {
      projectRootPath.createDirectories()
    }
    projectRootOrNull = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(projectRootPath)
    gradleJdkHome = requireJdkHome()
    gradleDistributionRoot = configureWrapper()
  }

  private fun collectAllowedRoots(roots: MutableList<String>) {
    roots.add(gradleJdkHome!!)
    roots.addAll(collectRootsInside(gradleJdkHome!!))
    roots.add(PathManager.getConfigPath())
    roots.add(gradleDistributionRoot.toString())
    roots.add(gradleUserHome.toString())
    roots.add(gradleUserHome.findOrCreateDirectory().toRealPath().toString())
    val javaHome = Environment.getVariable("JAVA_HOME")
    if (javaHome != null) roots.add(javaHome)
  }

  internal fun tearDown() {
    if (isTornDown) return
    isTornDown = true
    if (gradleJdkHome == null) {
      // setUpInWriteAction did not run
      runAll(
        { Disposer.dispose(testDisposable) },
        { tearDownExternalSystemTestCase() },
      )
      return
    }
    runAll(
      {
        WriteAction.runAndWait<RuntimeException> {
          val jdkTable = ProjectJdkTable.getInstance(project)
          jdkTable.allJdks.forEach { jdkTable.removeJdk(it) }
          for (sdk in removedSdks) {
            SdkConfigurationUtil.addSdk(sdk)
          }
          removedSdks.clear()
        }
      },
      {
        TestDialogManager.setTestDialog(TestDialog.DEFAULT)
        CompilerBuildTestUtil.deleteBuildSystemDirectory(project)
      },
      { deprecationError.set(null) },
      { GradleSystemSettings.getInstance().gradleVmOptions = "" },
      { resetGradleUserHomeIfNeeded() },
      { Disposer.dispose(testDisposable) },
      { tearDownExternalSystemTestCase() },
    )
  }

  /** The tearDown of ExternalSystemImportingTestCase and NioExternalSystemTestCase. */
  private fun tearDownExternalSystemTestCase() {
    runAll(
      { Disposer.dispose(executionOutputDisposable) },
      {
        val project = projectOrNull
        if (project != null && !project.isDisposed) {
          project.getExternalConfigurationDir().delete()
        }
      },
      { runInEdtAndWait { heavyTestFixture?.tearDown() } },
      { heavyTestFixture = null },
      { projectOrNull = null },
      { testDirOrNull?.deleteRecursively() },
      { ExternalSystemProgressNotificationManagerImpl.assertListenersReleased() },
      { ExternalSystemProgressNotificationManagerImpl.cleanupListeners() },
      // The place of UsefulTestCase.tearDown
      { Disposer.dispose(testRootDisposable) },
    )
  }

  /**
   * The JUnit 4 base allowed these threads until the end of its tearDown.
   * The JUnit 6 thread leak check runs after the fixture teardown, so the allowance stays until the application ends.
   */
  private fun ignoreGradleLongRunningThreads() {
    if (LONG_RUNNING_THREADS_ALLOWED.compareAndSet(false, true)) {
      val application = ApplicationManager.getApplication()
      ThreadLeakTracker.longRunningThreadCreated(application, "File lock request listener")
      ThreadLeakTracker.longRunningThreadCreated(application, "File lock release action executor")
    }
  }

  private fun configureWrapper(): Path {
    projectSettings!!.distributionType = DistributionType.DEFAULT_WRAPPED
    val projectRoot = projectRoot.toNioPath()
    generateGradleWrapper(projectRoot, currentGradleVersion)

    val gradleJarPath = getGradleDistributionJarPath(projectRoot)
    val gradleDistributionRootPath = gradleJarPath.parent.parent
    validateGradleJar(gradleJarPath)

    if (EelTestUtil.isLocalRun() && !gradleJarPath.exists()) {
      val localDistributionRoot = getLocalGradleDistributionRoot(currentGradleVersion)
      if (localDistributionRoot.exists() && !isSameFile(localDistributionRoot, gradleDistributionRootPath)) {
        gradleDistributionRootPath.delete(true)
        localDistributionRoot.copyRecursively(gradleDistributionRootPath)
      }
    }
    return gradleDistributionRootPath
  }

  private fun isSameFile(first: Path, second: Path): Boolean {
    if (first == second) return true
    if (!first.exists(LinkOption.NOFOLLOW_LINKS) || !second.exists(LinkOption.NOFOLLOW_LINKS)) return false
    return first.isSameFileAs(second)
  }

  private fun setUpGradleVmOptions() {
    val settings = GradleSystemSettings.getInstance()
    val defaultVmOptions = settings.gradleVmOptions ?: ""

    val requiredVmOptions = mutableSetOf<String>()
    configureGradleVmOptions(requiredVmOptions)

    val effectiveVmOptions = String.format("%s %s", defaultVmOptions, Strings.join(requiredVmOptions, " ")).trim { it <= ' ' }
    settings.gradleVmOptions = effectiveVmOptions
  }

  private fun configureGradleVmOptions(options: MutableSet<String>) {
    if (isGradleAtLeast("7.0") && !isWarningsAllowed) {
      options.add("-Dorg.gradle.warning.mode=fail")
    }
    this.options.gradleVmOptions.accept(options)
  }

  private fun installGradleJvmConfigurator() {
    ExternalSystemApiUtil.subscribe(project, GradleConstants.SYSTEM_ID, object : ExternalSystemSettingsListener<GradleProjectSettings> {
      override fun onProjectsLinked(settings: MutableCollection<GradleProjectSettings>) {
        for (projectSettings in settings) {
          projectSettings.gradleJvm = GRADLE_JDK_NAME
        }
      }
    }, testDisposable)
  }

  private fun configureJdkTable() {
    val custom = options.configureJdkTable
    if (custom != null) {
      custom.accept(this)
      return
    }
    cleanJdkTable()
    populateJdkTable(mutableListOf(createJdkFromJavaHome()))
  }

  private fun installExecutionDeprecationChecker() {
    val notificationManager = ExternalSystemProgressNotificationManager.getInstance()
    val notificationListener = object : ExternalSystemTaskNotificationListener {
      override fun onTaskOutput(id: ExternalSystemTaskId, text: String, processOutputType: ProcessOutputType) {
        if (text.contains("This is scheduled to be removed in Gradle") || text.contains("Deprecated Gradle features were used in this build")) {
          deprecationTextLineCount = 30
        }
        if (deprecationTextLineCount > 0) {
          deprecationTextBuilder.append(text)
          deprecationTextLineCount--
          if (deprecationTextLineCount == 0) {
            deprecationError.set(Couple.of("Deprecation warning from Gradle", deprecationTextBuilder.toString()))
            deprecationTextBuilder.setLength(0)
          }
        }
      }
    }
    notificationManager.addNotificationListener(notificationListener, testDisposable)
  }

  private fun createJdkFromJavaHome(): Sdk {
    val jdkHomeDir = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(Path.of(gradleJdkHome!!))
    val javaSdk = JavaSdk.getInstance()
    val javaSdkType: SdkType = javaSdk ?: SimpleJavaSdkType.getInstance()
    val jdk = SdkConfigurationUtil.setupSdk(arrayOfNulls<Sdk>(0), jdkHomeDir!!, javaSdkType, true, null, GRADLE_JDK_NAME)
    assertNotNull(jdk, "Cannot create JDK for $gradleJdkHome")
    return jdk!!
  }

  /** Replaces `UsefulTestCase.setRegistryPropertyForTest`. The value goes back to the default when [testRootDisposable] is disposed. */
  fun setRegistryPropertyForTest(property: String, value: String) {
    val registryValue = Registry.get(property)
    if (registryValue.isMultiValue) {
      registryValue.selectedOption = value
    }
    else {
      registryValue.setValue(value)
    }
    Disposer.register(testRootDisposable) { registryValue.resetToDefault() }
  }

  /** Replaces `UsefulTestCase.allowAccessToDirsIfExists`. It allows the VFS access to each existing directory until [testRootDisposable] is disposed. */
  fun allowAccessToDirsIfExists(vararg dirNames: String) {
    for (dirName in dirNames) {
      val dir = Path.of(dirName)
      if (dir.exists()) {
        VfsRootAccess.allowRootAccess(testRootDisposable, dir.toAbsolutePath().toString())
      }
    }
  }

  // ---------------------------------------------------------------------------------------------------------------------------------
  // GradleImportingTestCase
  // ---------------------------------------------------------------------------------------------------------------------------------

  fun requireJdkHome(): String {
    val custom = options.requireJdkHome
    if (custom != null) {
      return custom.apply(this)
    }
    return requireDefaultJdkHome()
  }

  /**
   * The JDK choice of the JUnit 4 `GradleImportingTestCase.requireJdkHome`. It ignores [GradleImportingFixtureOptions.requireJdkHome].
   * A [GradleImportingFixtureOptions.requireJdkHome] hook calls it for the JDK of the JUnit 4 base, as an override called `super`.
   */
  fun requireDefaultJdkHome(): String {
    return requireDefaultJdkHome(javaVersionRestriction)
  }

  /**
   * The JDK choice of [requireDefaultJdkHome] with [javaVersionRestriction] in place of the restriction of the test method.
   * It replaces the JUnit 4 `GradleImportingTestCase.requireJdkHome(currentGradleVersion, javaVersionRestriction)`.
   */
  fun requireDefaultJdkHome(javaVersionRestriction: JavaVersionRestriction): String {
    return requireJdkHome(testDisposable, project.getEelDescriptor(), currentGradleVersion, javaVersionRestriction)
  }

  /** The JUnit 4 `createImportSpec` of `GradleImportingTestCase` with the [GradleImportingFixtureOptions.importSpec] hook. */
  fun createImportSpec(): ImportSpec {
    val externalSystemImportSpec = ImportSpecBuilder(project, externalSystemId)
      .use(ProgressExecutionMode.MODAL_SYNC)
      .build()
    val importSpec = ImportSpecBuilder(externalSystemImportSpec)
      .withArguments("--stacktrace")
      .build()
    return options.importSpec.apply(importSpec)
  }

  /** Imports [config] as the root build script. It applies [GradleImportingFixtureOptions.configTransformer] first. */
  @Throws(IOException::class)
  fun importProject(config: @NonNls String) {
    importProject(options.configTransformer.apply(config), null)
  }

  @Throws(IOException::class)
  fun importProject(config: String, skipIndexing: Boolean?) {
    var effectiveConfig = config
    if (IS_UNDER_TEAMCITY) {
      effectiveConfig = injectRepo(effectiveConfig)
    }
    createProjectConfig(effectiveConfig)
    importProject(skipIndexing)
  }

  /** Replaces the Kotlin extension `GradleImportingTestCase.importProject { }`. */
  fun importProject(configure: TestGradleBuildScriptBuilder.() -> Unit) {
    importProject(script(configure))
  }

  fun importProject(skipIndexing: Boolean?) {
    if (skipIndexing != null) {
      PlatformTestUtil.withSystemProperty<RuntimeException>("idea.skip.indices.initialization", skipIndexing.toString()) {
        importProject()
      }
    }
    else {
      importProject()
    }
  }

  fun importProject() {
    importLinkedProject()
    handleDeprecationError(deprecationError.get())
  }

  @Throws(IOException::class)
  fun importProjectUsingSingeModulePerGradleProject(config: @NonNls String) {
    currentExternalProjectSettings.isResolveModulePerSourceSet = false
    importProject(config)
  }

  fun importProjectUsingSingeModulePerGradleProject() {
    currentExternalProjectSettings.isResolveModulePerSourceSet = false
    importProject()
  }

  /** The `importProject()` of ExternalSystemImportingTestCase. */
  private fun importLinkedProject() {
    val systemSettings = ExternalSystemApiUtil.getSettings(project, externalSystemId) as GradleSettings
    val projectSettings = currentExternalProjectSettings
    projectSettings.externalProjectPath = projectPath
    val projects = HashSet<GradleProjectSettings>(systemSettings.linkedProjectsSettings)
    projects.remove(projectSettings)
    projects.add(projectSettings)
    systemSettings.setLinkedProjectsSettings(projects)

    val error = Ref.create<Couple<String>?>()
    val importSpec = createImportSpec()
    val callback = importSpec.callback
    val importSpecBuilder = ImportSpecBuilder(importSpec)
    if (callback == null || callback is ImportSpecBuilder.DefaultProjectRefreshCallback) {
      importSpecBuilder.callback(object : ExternalProjectRefreshCallback {
        override fun onSuccess(externalProject: DataNode<ProjectData>?) {
          if (externalProject == null) {
            System.err.println("Got null External project after import")
            return
          }
          try {
            ProjectDataManager.getInstance().importData(externalProject, project)
          }
          catch (ex: Throwable) {
            ex.printStackTrace(System.err)
            error.set(Couple.of("Exception occurred in `ProjectDataManager.importData` (see output for the details)", null))
          }
        }

        override fun onFailure(errorMessage: String, errorDetails: String?) {
          error.set(Couple.of(errorMessage, errorDetails))
        }
      })
    }

    // await for all background activities to complete
    waitForProjectActivity(project) {
      ExternalSystemUtil.refreshProjects(importSpecBuilder)
    }

    val errorInfo = error.get()
    if (errorInfo != null) {
      handleImportFailure(errorInfo.first, errorInfo.second)
    }
  }

  fun handleImportFailure(errorMessage: String, errorDetails: String?) {
    importFailureHandler.handleImportFailure(this, errorMessage, errorDetails)
  }

  private fun handleDeprecationError(errorInfo: Couple<String>?) {
    if (errorInfo == null || isWarningsAllowed) return
    handleImportFailure(errorInfo.first!!, errorInfo.second)
  }

  /** Applies [GradleImportingFixtureOptions.injectRepo], or the JUnit 4 Maven repository patch. */
  fun injectRepo(config: @NonNls String): String {
    val custom = options.injectRepo
    if (custom != null) {
      return custom.apply(config)
    }
    return injectMavenRepository(config)
  }

  fun script(configure: Consumer<TestGradleBuildScriptBuilder>): String {
    val builder = createBuildScriptBuilder()
    configure.accept(builder)
    return builder.generate()
  }

  fun settingsScript(configure: Consumer<GradleSettingScriptBuilder<*>>): String {
    val builder = GradleSettingScriptBuilder.create(currentGradleVersion, GradleDsl.GROOVY)
    configure.accept(builder)
    return builder.generate()
  }

  fun cleanJdkTable() {
    removedSdks.clear()
    val jdkTable = ProjectJdkTable.getInstance(project)
    for (sdk in jdkTable.allJdks) {
      jdkTable.removeJdk(sdk)
      if (GRADLE_JDK_NAME == sdk.name) continue
      removedSdks.add(sdk)
    }
  }

  fun populateJdkTable(jdks: List<Sdk>) {
    for (jdk in jdks) {
      ProjectJdkTable.getInstance(project).addJdk(jdk)
    }
  }

  fun createBuildScriptBuilder(): TestGradleBuildScriptBuilder = TestGradleBuildScriptBuilder(currentGradleVersion)
    .addPrefix(MAVEN_REPOSITORY_PATCH_PLACE, "")

  fun createEmptyGradleRunConfiguration(name: String): GradleRunConfiguration {
    val runManager = RunManagerEx.getInstanceEx(project)
    val settings = runManager.createConfiguration(name, GradleExternalTaskConfigurationType::class.java)
    return settings.configuration as GradleRunConfiguration
  }

  @Throws(IOException::class)
  fun createSettingsFile(content: @NonNls String): VirtualFile = createProjectSubFile("settings.gradle", content)

  /** Replaces the Kotlin extension `GradleImportingTestCase.createSettingsFile { }`. */
  @JvmOverloads
  fun createSettingsFile(
    relativeModulePath: String = ".",
    gradleDsl: GradleDsl = GradleDsl.GROOVY,
    configure: GradleSettingScriptBuilder<*>.() -> Unit,
  ): VirtualFile {
    return runWriteActionAndWait {
      projectRoot.findOrCreateDirectory(relativeModulePath)
        .findOrCreateFile(gradleDsl.settingsScriptName).apply {
          writeText(settingsScript(configure))
        }
    }
  }

  /** Replaces the Kotlin extension `GradleImportingTestCase.createBuildFile { }`. */
  @JvmOverloads
  fun createBuildFile(
    relativeModulePath: String = ".",
    gradleDsl: GradleDsl = GradleDsl.GROOVY,
    configure: TestGradleBuildScriptBuilder.() -> Unit,
  ): VirtualFile {
    return runWriteActionAndWait {
      projectRoot.findOrCreateDirectory(relativeModulePath)
        .findOrCreateFile(gradleDsl.buildScriptName).apply {
          writeText(script(configure))
        }
    }
  }

  /** Replaces the Kotlin extension `GradleImportingTestCase.createGradleWrapper`. */
  @JvmOverloads
  fun createGradleWrapper(relativeModulePath: String = ".") {
    runWriteActionAndWait {
      projectRoot.findOrCreateDirectory(relativeModulePath)
        .createGradleWrapper(currentGradleVersion)
    }
  }

  /**
   * Produces the settings content and creates the necessary directories.
   * @return a block of `include 'project-name'` lines for settings.gradle
   */
  fun including(vararg projects: String): String = including(projectRoot, *projects)

  fun including(root: VirtualFile?, vararg projects: String): String {
    assertNotNull(root)
    return TestGradleSettingsScriptHelper(root!!.toNioPath(), projects as Array<String>).build()
  }

  fun assertMergedModuleCompileLibDepScope(moduleName: String, depName: String) {
    assertModuleLibDepScope(moduleName, depName, DependencyScope.COMPILE)
  }

  fun assertMergedModuleCompileModuleDepScope(moduleName: String, depName: String) {
    assertModuleModuleDepScope(moduleName, depName, DependencyScope.COMPILE)
  }

  fun isGradleOlderThan(ver: String): Boolean = GradleVersionUtil.isGradleOlderThan(currentGradleBaseVersion, ver)

  fun isGradleAtLeast(ver: String): Boolean = GradleVersionUtil.isGradleAtLeast(currentGradleBaseVersion, ver)

  fun convertToLibraryName(fsRoot: VirtualFile): String = "Gradle: ${fsRoot.name}"

  fun enableGradleDebugWithSuspend() {
    val settings = GradleSystemSettings.getInstance()
    val currentOptions = settings.gradleVmOptions ?: ""
    settings.gradleVmOptions = "$currentOptions -agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=5005"
  }

  @Throws(IOException::class)
  fun overrideGradleUserHome(relativeUserHomePath: String) {
    val gradleUserHome = testDir.resolve(relativeUserHomePath)
    if (gradleDistributionRoot!!.exists()) {
      val targetGradleDistribution = getGradleDistributionRoot(gradleUserHome, currentGradleVersion)
      targetGradleDistribution.createParentDirectories()
      gradleDistributionRoot!!.copyRecursively(targetGradleDistribution)
    }
    GradleSettings.getInstance(project).setServiceDirectoryPath(gradleUserHome.toString())
  }

  fun resetGradleUserHomeIfNeeded() {
    if (originalGradleUserHome != gradleUserHome) {
      val normalizedOldGradleUserHome = originalGradleUserHome!!.normalize().toString()
      val canonicalOldGradleUserHome = FileUtil.toCanonicalPath(normalizedOldGradleUserHome)
      GradleSettings.getInstance(project).setServiceDirectoryPath(canonicalOldGradleUserHome)
    }
  }

  /** Replaces the JUnit 4 extension `assumeOnLocalEnvironmentOnly` of `gradleTestEelUtil.kt`. */
  fun assumeOnLocalEnvironmentOnly(cause: String) {
    Assumptions.assumeTrue(LocalEelDescriptor == project.getEelDescriptor()) { "Unable to run the test on a non-local environment: $cause" }
  }

  // ---------------------------------------------------------------------------------------------------------------------------------
  // JavaExternalSystemImportingTestCase
  // ---------------------------------------------------------------------------------------------------------------------------------

  fun compileModules(vararg moduleNames: String) {
    compileModules(project, useProjectTaskManager, *moduleNames)
  }

  fun buildArtifacts(vararg artifactNames: String) {
    buildArtifacts(project, useProjectTaskManager, *artifactNames)
  }

  fun findArtifact(project: Project, artifactName: String): Artifact {
    return ReadAction.compute<Artifact, RuntimeException> { ArtifactsTestUtil.findArtifact(project, artifactName) }
  }

  fun assertArtifactOutputPath(artifactName: String, expected: String) {
    val artifact = findArtifact(project, artifactName)
    assertEquals(expected, PathUtil.toSystemIndependentName(artifact.outputPath))
  }

  fun assertArtifactOutput(artifactName: String, fs: TestFileSystemItem) {
    val artifact = findArtifact(project, artifactName)
    val outputFile: String = checkNotNull(artifact.outputFilePath)
    val file = File(outputFile)
    assertTrue(file.exists())
    fs.assertFileEqual(file)
  }

  fun assertModuleOutputs(moduleName: String, vararg outputs: String) {
    val module = getModule(moduleName)
    val outputPaths = CompilerPaths.getOutputPaths(arrayOf(module))
      .map { getAbsolutePath(it) }
    assertUnorderedElementsAreEqual(outputPaths, *outputs)
    val outputPathsFromEnumerator = OrderEnumerator.orderEntries(module)
      .withoutSdk()
      .withoutLibraries()
      .withoutDepModules()
      .classes()
      .urls
      .map { VfsUtilCore.urlToPath(it) }
    assertUnorderedElementsAreEqual(outputPathsFromEnumerator, *outputs)
  }

  fun assertModuleOutput(moduleName: String, output: String, testOutput: String) {
    val e = getCompilerExtension(moduleName)
    assertFalse(e.isCompilerOutputPathInherited)
    assertEquals(output, getAbsolutePath(e.compilerOutputUrl))
    assertEquals(testOutput, getAbsolutePath(e.compilerOutputUrlForTests))
  }

  fun assertModuleInheritedOutput(moduleName: String) {
    val e = getCompilerExtension(moduleName)
    assertTrue(e.isCompilerOutputPathInherited)
  }

  fun getCompilerExtension(module: String): CompilerModuleExtension = CompilerModuleExtension.getInstance(getModule(module))!!

  fun assertArtifacts(vararg expectedNames: String) {
    val artifacts = ReadAction.compute<List<Artifact>, RuntimeException> {
      ArtifactManager.getInstance(project).allArtifactsIncludingInvalid
    }
    assertUnorderedElementsAreEqual(artifacts.map { it.name }, *expectedNames)
  }

  // ---------------------------------------------------------------------------------------------------------------------------------
  // ExternalSystemImportingTestCase
  // ---------------------------------------------------------------------------------------------------------------------------------

  fun assertModulesContains(vararg expectedNames: String) {
    ModuleAssertions.assertModulesContains(project, *expectedNames)
  }

  fun assertModules(vararg expectedNames: String) {
    ModuleAssertions.assertModules(project, *expectedNames)
  }

  fun assertModules(expectedNames: List<String>) {
    ModuleAssertions.assertModules(project, expectedNames)
  }

  fun assertContentRoots(moduleName: String, vararg expectedRoots: String) {
    ContentRootAssertions.assertContentRoots(project, moduleName, expectedRoots.map { Path.of(it) })
  }

  fun assertNoSourceRoots(moduleName: String) {
    assertSourceRoots(moduleName) { }
  }

  fun assertSourceRoots(moduleName: String, applyAssertion: Consumer<ExternalSystemSourceRootAssertion<String>>) {
    ExternalSystemSourceRootAssertion.assertSourceRoots(applyAssertion) { type, expectedRoots ->
      assertSourceRoots(moduleName, type, expectedRoots)
    }
  }

  fun assertSourceRoots(moduleName: String, type: ExternalSystemSourceType, expectedRoots: List<String>) {
    SourceRootAssertions.assertSourceRoots(project, moduleName, { type == it.exType }, expectedRoots.map { Path.of(it) }) {
      "$moduleName source root of type $type"
    }
  }

  fun assertExcludes(moduleName: String, vararg expectedExcludes: String) {
    val contentRoot = getContentRoot(moduleName)
    doAssertContentFolders(contentRoot, contentRoot.excludeFolders.asList(), *expectedExcludes)
  }

  fun assertExcludePatterns(moduleName: String, vararg expectedPatterns: String) {
    val contentRoot = getContentRoot(moduleName)
    assertUnorderedElementsAreEqual(contentRoot.excludePatterns, expectedPatterns.asList())
  }

  fun assertNoExcludePatterns(moduleName: String, vararg nonExpectedPatterns: String) {
    val contentRoot = getContentRoot(moduleName)
    // The check of UsefulTestCase.assertDoesntContain
    val actual = contentRoot.excludePatterns
    val present = nonExpectedPatterns.filter { it in actual }
    assertTrue(present.isEmpty()) { "Expected no $present in $actual" }
  }

  fun assertContentRootExcludes(moduleName: String, contentRoot: String, vararg expectedExcludes: String) {
    val root = getContentRoot(moduleName, contentRoot)
    doAssertContentFolders(root, root.excludeFolders.asList(), *expectedExcludes)
  }

  fun assertGeneratedSourceFolders(moduleName: String, rootType: JavaSourceRootType, expectedSources: List<String>) {
    assertSourceFolders(moduleName, rootType, { isGeneratedSource(it, rootType) }, expectedSources)
  }

  fun assertGeneratedResourceFolders(moduleName: String, rootType: JavaResourceRootType, expectedSources: List<String>) {
    assertSourceFolders(moduleName, rootType, { isGeneratedResource(it, rootType) }, expectedSources)
  }

  private fun assertSourceFolders(
    moduleName: String,
    rootType: JpsModuleSourceRootType<*>,
    sourceFolderFilter: Predicate<SourceFolder>,
    expectedSources: List<String>,
  ) {
    val actualSources = ArrayList<String>()
    for (contentRoot in getContentRoots(moduleName)) {
      for (sourceFolder in contentRoot.getSourceFolders(rootType)) {
        if (sourceFolderFilter.test(sourceFolder)) {
          actualSources.add(VirtualFileManager.extractPath(sourceFolder.url))
        }
      }
    }
    assertUnorderedElementsAreEqual(actualSources, expectedSources)
  }

  @JvmOverloads
  fun assertModuleLibDep(moduleName: String, depName: String, classesPath: String? = null) {
    assertModuleLibDep(moduleName, depName, classesPath, null, null)
  }

  fun assertModuleLibDep(moduleName: String, depName: String, classesPath: String?, sourcePath: String?, javadocPath: String?) {
    val lib = getModuleLibDeps(moduleName, depName).firstOrNull()
    assertNotNull(lib) {
      "Failed to find dependency with name [$depName] in module [$moduleName]\n" +
      "Available dependencies: ${collectModuleDepsNames(moduleName, LibraryOrderEntry::class.java)}"
    }
    assertModuleLibDepPath(lib, OrderRootType.CLASSES, classesPath?.let { listOf(it) })
    assertModuleLibDepPath(lib, OrderRootType.SOURCES, sourcePath?.let { listOf(it) })
    assertModuleLibDepPath(lib, JavadocOrderRootType.getInstance(), javadocPath?.let { listOf(it) })
  }

  fun assertModuleLibDep(
    moduleName: String,
    depName: String,
    classesPaths: List<String>?,
    sourcePaths: List<String>?,
    javadocPaths: List<String>?,
  ) {
    val lib = getModuleLibDeps(moduleName, depName).firstOrNull()
    assertModuleLibDepPath(lib, OrderRootType.CLASSES, classesPaths)
    assertModuleLibDepPath(lib, OrderRootType.SOURCES, sourcePaths)
    assertModuleLibDepPath(lib, JavadocOrderRootType.getInstance(), javadocPaths)
  }

  private fun assertModuleLibDepPath(lib: LibraryOrderEntry?, type: OrderRootType, paths: List<String>?) {
    assertNotNull(lib)
    if (paths == null) return
    assertUnorderedPathsAreEqual(lib!!.getRootUrls(type).asList(), paths)
    // also check the library because it may contain slight different set of urls (e.g. with duplicates)
    val library = lib.library
    assertNotNull(library)
    assertUnorderedPathsAreEqual(library!!.getUrls(type).asList(), paths)
  }

  fun assertModuleLibDepScope(moduleName: String, depName: String, vararg scopes: DependencyScope) {
    val deps = getModuleLibDeps(moduleName, depName)
    assertUnorderedElementsAreEqual(deps.map { it.scope }, *scopes)
  }

  fun getModuleLibDeps(moduleName: String, depName: String): List<LibraryOrderEntry> =
    getModuleDep(moduleName, depName, LibraryOrderEntry::class.java)

  fun assertModuleLibDeps(moduleName: String, vararg expectedDeps: String) {
    assertModuleDeps(moduleName, LibraryOrderEntry::class.java, *expectedDeps)
  }

  fun assertModuleLibDeps(predicate: BiPredicate<in String, in String>, moduleName: String, vararg expectedDeps: String) {
    assertOrderedElementsAreEqual(predicate, collectModuleDepsNames(moduleName, LibraryOrderEntry::class.java), *expectedDeps)
  }

  fun assertExportedDeps(moduleName: String, vararg expectedDeps: String) {
    val actual = ArrayList<String>()
    getRootManager(moduleName).orderEntries().withoutSdk().withoutModuleSourceEntries().exportedOnly().process(object : RootPolicy<Any?>() {
      override fun visitModuleOrderEntry(e: ModuleOrderEntry, value: Any?): Any? {
        actual.add(e.moduleName)
        return null
      }

      override fun visitLibraryOrderEntry(e: LibraryOrderEntry, value: Any?): Any? {
        actual.add(e.libraryName!!)
        return null
      }
    }, null)
    assertOrderedElementsAreEqual(actual, *expectedDeps)
  }

  fun assertModuleModuleDeps(moduleName: String, vararg expectedDeps: String) {
    assertModuleDeps(moduleName, ModuleOrderEntry::class.java, *expectedDeps)
  }

  private fun assertModuleDeps(moduleName: String, clazz: Class<out OrderEntry>, vararg expectedDeps: String) {
    assertOrderedElementsAreEqual(collectModuleDepsNames(moduleName, clazz), *expectedDeps)
  }

  fun assertProductionOnTestDependencies(moduleName: String, vararg expectedDeps: String) {
    val actual = collectModuleDepsNames(moduleName) { it is ModuleOrderEntry && it.isProductionOnTestDependency }
    assertOrderedElementsAreEqual(actual, *expectedDeps)
  }

  fun assertModuleModuleDepScope(moduleName: String, depName: String, vararg scopes: DependencyScope) {
    val deps = getModuleDep(moduleName, depName, ModuleOrderEntry::class.java)
    assertUnorderedElementsAreEqual(deps.map { it.scope }, *scopes)
  }

  private fun collectModuleDepsNames(moduleName: String, predicate: Predicate<in OrderEntry>): List<String> {
    return getRootManager(moduleName).orderEntries.filter { predicate.test(it) }.map { it.presentableName }
  }

  private fun collectModuleDepsNames(moduleName: String, clazz: Class<*>): List<String> {
    return collectModuleDepsNames(moduleName) { clazz.isInstance(it) }
  }

  private fun <T> getModuleDep(moduleName: String, depName: String, clazz: Class<T>): List<T> {
    val deps = ArrayList<T>()
    for (e in getRootManager(moduleName).orderEntries) {
      if (clazz.isInstance(e) && e.presentableName == depName) {
        deps.add(clazz.cast(e))
      }
    }
    assertNotNull(deps) { "Dependency not found: $depName\namong: ${collectModuleDepsNames(moduleName, clazz)}" }
    return deps
  }

  fun assertProjectLibraries(vararg expectedNames: String) {
    val actualNames = LibraryTablesRegistrar.getInstance().getLibraryTable(project).libraries.map { it.name ?: "<unnamed>" }
    assertUnorderedElementsAreEqual(actualNames, *expectedNames)
  }

  fun assertModuleGroupPath(moduleName: String, vararg expected: String) {
    val path = ModuleManager.getInstance(project).getModuleGroupPath(getModule(moduleName))
    if (expected.isEmpty()) {
      assertNull(path)
    }
    else {
      assertNotNull(path)
      assertOrderedElementsAreEqual(path!!.asList(), *expected)
    }
  }

  private fun getContentRoot(moduleName: String): ContentEntry {
    val ee = getContentRoots(moduleName)
    val roots = ee.map { it.url }
    assertEquals(1, ee.size) { "Several content roots found: [${StringUtil.join(roots, ", ")}]" }
    return ee[0]
  }

  private fun getContentRoot(moduleName: String, path: String): ContentEntry {
    for (e in getContentRoots(moduleName)) {
      if (e.url == VfsUtilCore.pathToUrl(path)) return e
    }
    throw AssertionError("content root not found")
  }

  fun getContentRoots(moduleName: String): Array<ContentEntry> = getRootManager(moduleName).contentEntries

  fun getRootManager(module: String): ModuleRootManager = ModuleRootManager.getInstance(getModule(module))

  fun ignoreData(booleanFunction: Predicate<in DataNode<*>>, ignored: Boolean) {
    val externalProjectInfo = ProjectDataManagerImpl.getInstance()
      .getExternalProjectData(project, externalSystemId, currentExternalProjectSettings.externalProjectPath)
    assertNotNull(externalProjectInfo)

    val projectDataNode = externalProjectInfo!!.externalProjectStructure
    assertNotNull(projectDataNode)

    val nodes = ExternalSystemApiUtil.findAllRecursively(projectDataNode!!) { booleanFunction.test(it) }
    for (node in nodes) {
      node.visit { dataNode -> dataNode.isIgnored = ignored }
    }
    importData(projectDataNode, project)
  }

  fun findSource(moduleName: String, sourcePath: String): SourceFolder? = findSource(getRootManager(moduleName), sourcePath)

  fun findSource(moduleRootManager: ModuleRootModel, sourcePath: String): SourceFolder? {
    val contentRoots = moduleRootManager.contentEntries
    val module = moduleRootManager.module
    val rootUrl = getAbsolutePath(ExternalSystemApiUtil.getExternalProjectPath(module)!!)
    for (contentRoot in contentRoots) {
      for (f in contentRoot.sourceFolders) {
        val folderPath = getAbsolutePath(f.url)
        val rootPath = getAbsolutePath("$rootUrl/$sourcePath")
        if (folderPath == rootPath) return f
      }
    }
    return null
  }

  // ---------------------------------------------------------------------------------------------------------------------------------
  // NioExternalSystemTestCase
  // ---------------------------------------------------------------------------------------------------------------------------------

  fun path(relativePath: String): @SystemIndependent String = PathUtil.toSystemIndependentName(getProjectPath(relativePath).toString())

  fun getProjectPath(relativePath: String): Path = Path.of(projectRoot.path).resolve(relativePath)

  fun createModule(name: String, type: ModuleType<*>): Module {
    return WriteCommandAction.writeCommandAction(project).compute<Module, IOException> {
      val file = createProjectSubFile("$name/$name.iml")
      val module = ModuleManager.getInstance(project).newModule(file.path, type.id)
      PsiTestUtil.addContentRoot(module, file.parent)
      module
    }
  }

  fun createProjectConfig(config: @NonNls String): VirtualFile = createConfigFile(projectRoot, config).also { projectConfigOrNull = it }

  fun createConfigFile(dir: VirtualFile, config: String): VirtualFile {
    val configFile = WriteAction.computeAndWait<VirtualFile, IOException> {
      dir.findChild(externalSystemConfigFileName) ?: dir.createChildData(null, externalSystemConfigFileName)
    }
    setFileContent(configFile, config, true)
    return configFile
  }

  @Throws(IOException::class)
  fun createProjectSubDirs(vararg relativePaths: String) {
    for (path in relativePaths) {
      createProjectSubDir(path)
    }
  }

  @Throws(IOException::class)
  fun createProjectSubDir(relativePath: String): VirtualFile? {
    val directory = getProjectPath(relativePath)
    directory.createDirectories()
    return VirtualFileManager.getInstance().refreshAndFindFileByNioPath(directory)
  }

  @Throws(IOException::class)
  fun createProjectSubFile(relativePath: String): VirtualFile {
    val file = getProjectPath(relativePath)
    file.createParentDirectories()
    if (!file.exists()) {
      file.createFile()
    }
    if (!file.exists()) {
      throw AssertionError("Unable to create the project sub file: $file")
    }
    return VirtualFileManager.getInstance().refreshAndFindFileByNioPath(file)!!
  }

  @Throws(IOException::class)
  fun createProjectSubFile(relativePath: String, content: String): VirtualFile {
    val file = createProjectSubFile(relativePath)
    setFileContent(file, content, false)
    return file
  }

  @Throws(IOException::class)
  fun createProjectJarSubFile(relativePath: String, vararg contentEntries: Pair<ByteArraySequence?, String?>): VirtualFile {
    assertTrue(FileUtilRt.extensionEquals(relativePath, "jar")) { "Use 'jar' extension for JAR files: '$relativePath'" }
    val file = getProjectPath(relativePath)
    file.createParentDirectories()
    file.createFile()
    if (!file.exists()) {
      throw AssertionError("Unable to create the project sub file: $file")
    }
    val manifest = Manifest()
    manifest.mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
    file.outputStream().use { output ->
      JarOutputStream(output, manifest).use { jar ->
        for (contentEntry in contentEntries) {
          addJarEntry(contentEntry.first!!.toBytes(), contentEntry.second!!, jar)
        }
      }
    }
    val virtualFile = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(file)!!
    return JarFileSystem.getInstance().getJarRootForLocalFile(virtualFile)!!
  }

  private fun addJarEntry(bytes: ByteArray, path: String, target: JarOutputStream) {
    val entry = JarEntry(path.replace("\\", "/"))
    target.putNextEntry(entry)
    target.write(bytes)
    target.close()
  }

  fun getModule(name: String): Module = getModule(project, name)

  fun getModule(project: Project, name: String): Module {
    val m = ReadAction.compute<Module?, RuntimeException> { ModuleManager.getInstance(project).findModuleByName(name) }
    assertNotNull(m) { "Module $name not found" }
    return m!!
  }

  fun setFileContent(file: VirtualFile, content: String, advanceStamps: Boolean) {
    WriteAction.runAndWait<IOException> {
      if (advanceStamps) {
        file.setBinaryContent(content.toByteArray(StandardCharsets.UTF_8), -1, file.timeStamp + 4000)
      }
      else {
        file.setBinaryContent(content.toByteArray(StandardCharsets.UTF_8), file.modificationStamp, file.timeStamp)
      }
    }
  }

  companion object {
    const val BASE_GRADLE_VERSION: String = com.intellij.gradle.testFramework.GradleTestVersions.BASE_GRADLE_VERSION

    /** The same value as `UsefulTestCase.IS_UNDER_TEAMCITY`. */
    @JvmField
    val IS_UNDER_TEAMCITY: Boolean = System.getenv("TEAMCITY_VERSION") != null

    private const val GRADLE_JDK_NAME: String = "Gradle JDK"
    private const val GRADLE_DAEMON_TTL_MS = 10000
    private const val MAVEN_REPOSITORY_PATCH_PLACE = "// Place for Maven repository patch"

    private val LONG_RUNNING_THREADS_ALLOWED = AtomicBoolean(false)

    /** The JUnit 4 `handleImportFailure` of `GradleImportingTestCase` and `ExternalSystemImportingTestCase`. */
    @JvmField
    val DEFAULT_IMPORT_FAILURE_HANDLER: GradleImportFailureHandler = GradleImportFailureHandler { _, errorMessage, errorDetails ->
      val combinedMessage = errorMessage + "\n" + errorDetails
      if (combinedMessage.contains("org.gradle.wrapper.Download.download") && combinedMessage.contains("java.net.SocketException")) {
        // The message of ExternalResourcesChecker.reportUnavailability, which throws a JUnit 4 exception
        Assumptions.abort<Unit>("Resource 'Gradle distribution service' is not available")
      }
      var failureMsg = "Import failed: $errorMessage"
      if (!errorDetails.isNullOrEmpty()) {
        failureMsg += "\nError details: \n$errorDetails"
      }
      fail<Unit>(failureMsg)
    }

    /** A failure handler that ignores each failure, as `BuildViewMessagesImportingTestCase` did. */
    @JvmField
    val IGNORE_IMPORT_FAILURE_HANDLER: GradleImportFailureHandler = GradleImportFailureHandler { _, _, _ -> }

    /** The Maven repository patch of the JUnit 4 `injectRepo`. */
    @JvmStatic
    fun injectMavenRepository(config: @NonNls String): String {
      val mavenRepositoryPatch =
        """
        allprojects {
            repositories {
                maven {
                    url = 'https://repo.labs.intellij.net/repo1'
                }
            }
        }

        """.trimIndent()
      if (config.contains(MAVEN_REPOSITORY_PATCH_PLACE)) {
        return config.replace(MAVEN_REPOSITORY_PATCH_PLACE, mavenRepositoryPatch)
      }
      else {
        return mavenRepositoryPatch + config
      }
    }

    @JvmStatic
    fun collectRootsInside(root: String): Collection<String> {
      val roots = mutableListOf<String>()
      roots.add(root)
      Path.of(root).walk()
        .forEach {
          val canonicalPath = it.toCanonicalPath()
          if (!FileUtil.isAncestor(canonicalPath, canonicalPath, false)) {
            roots.add(canonicalPath)
          }
        }
      return roots
    }

    @JvmStatic
    fun getAbsolutePath(path: String?): String {
      var result = VfsUtilCore.urlToPath(path)
      result = FileUtil.toCanonicalPath(result)
      return FileUtil.toSystemIndependentName(result)
    }

    @JvmStatic
    fun <T> assertOrderedElementsAreEqual(actual: Collection<T>, expected: Collection<T>) {
      assertOrderedElementsAreEqual(actual, *(expected as Collection<Any?>).toTypedArray())
    }

    @JvmStatic
    fun <T> assertUnorderedElementsAreEqual(actual: Collection<T>, expected: Collection<T>) {
      assertEquals(HashSet(expected), HashSet(actual))
    }

    @JvmStatic
    fun assertUnorderedPathsAreEqual(actual: Collection<String>, expected: Collection<String>) {
      assertEquals(CollectionFactory.createFilePathSet(expected), CollectionFactory.createFilePathSet(actual))
    }

    @JvmStatic
    fun <T> assertUnorderedElementsAreEqual(actual: Array<T>, vararg expected: T) {
      assertUnorderedElementsAreEqual(actual.asList(), expected.asList())
    }

    @JvmStatic
    fun <T> assertUnorderedElementsAreEqual(actual: Collection<T>, vararg expected: T) {
      assertUnorderedElementsAreEqual(actual, expected.asList())
    }

    @JvmStatic
    fun <U> assertOrderedElementsAreEqual(actual: Collection<U>, vararg expected: Any?) {
      assertOrderedElementsAreEqual<U, Any?>({ a, e -> a == e }, actual, *expected)
    }

    @JvmStatic
    fun <U, T> assertOrderedElementsAreEqual(predicate: BiPredicate<in U, in T>, actual: Collection<U>, vararg expected: T) {
      val s = "\nexpected: ${expected.asList()}\nactual: ${ArrayList(actual)}"
      assertEquals(expected.size, actual.size, s)
      val actualList = ArrayList(actual)
      for (i in expected.indices) {
        assertTrue(predicate.test(actualList[i], expected[i]), s)
      }
    }

    @JvmStatic
    fun <T> assertContain(actual: List<T>, vararg expected: T) {
      val expectedList = expected.asList()
      assertTrue(actual.containsAll(expectedList), "expected: $expectedList\nactual: $actual")
    }

    private fun isGeneratedSource(sourceFolder: SourceFolder, rootType: JavaSourceRootType): Boolean {
      val properties = sourceFolder.jpsElement.getProperties(rootType)
      return properties != null && properties.isForGeneratedSources
    }

    private fun isGeneratedResource(sourceFolder: SourceFolder, rootType: JavaResourceRootType): Boolean {
      val properties = sourceFolder.jpsElement.getProperties(rootType)
      return properties != null && properties.isForGeneratedSources
    }

    private fun doAssertContentFolders(e: ContentEntry, folders: List<ContentFolder>, vararg expected: String) {
      val actual = ArrayList<String>()
      for (f in folders) {
        val rootUrl = e.url
        var folderUrl = f.url
        if (folderUrl.startsWith(rootUrl)) {
          val length = rootUrl.length + 1
          folderUrl = folderUrl.substring(minOf(length, folderUrl.length))
        }
        actual.add(folderUrl)
      }
      assertOrderedElementsAreEqual(actual, expected.asList())
    }
  }
}
