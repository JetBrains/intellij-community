// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compiler

import com.intellij.compiler.artifacts.ArtifactsTestFixture
import com.intellij.compiler.impl.CompileDriver
import com.intellij.compiler.impl.ExitStatus
import com.intellij.compiler.server.BuildManager
import com.intellij.ide.highlighter.ModuleFileType
import com.intellij.ide.highlighter.ProjectFileType
import com.intellij.java.testFramework.backend.CompilerTestUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.compiler.CompilationStatusListener
import com.intellij.openapi.compiler.CompileContext
import com.intellij.openapi.compiler.CompileScope
import com.intellij.openapi.compiler.CompileStatusNotification
import com.intellij.openapi.compiler.CompilerManager
import com.intellij.openapi.compiler.CompilerMessageCategory
import com.intellij.openapi.compiler.CompilerTopics
import com.intellij.openapi.fileEditor.impl.LoadTextUtil
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.projectRoots.impl.JavaAwareProjectJdkTableImpl
import com.intellij.openapi.roots.CompilerModuleExtension
import com.intellij.openapi.roots.CompilerProjectExtension
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.NewVirtualFile
import com.intellij.packaging.artifacts.Artifact
import com.intellij.packaging.artifacts.ArtifactManager
import com.intellij.packaging.impl.compiler.ArtifactCompileScope
import com.intellij.pom.java.LanguageLevel
import com.intellij.testFramework.CompilerBuildTestUtil
import com.intellij.testFramework.CompilerTester
import com.intellij.testFramework.HeavyTestHelper
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.OpenProjectTaskBuilder
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.TestLoggerFactory
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.common.runAll
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.concurrency.Semaphore
import com.intellij.util.io.DirectoryContentSpec
import com.intellij.util.io.TestFileSystemBuilder
import com.intellij.util.io.TestFileSystemItem
import com.intellij.util.io.assertMatches
import com.intellij.workspaceModel.ide.impl.WorkspaceModelCacheImpl
import org.jetbrains.annotations.TestOnly
import org.jetbrains.jps.util.JpsPathUtil
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.function.Consumer

/**
 * Creates a [CompilerTestFixture] with a new project for each test. Declare it as an instance field.
 * The JUnit 6 replacement of [BaseCompilerTestCase] and [com.intellij.compiler.artifacts.ArtifactCompilerTestCase].
 *
 * [projectLanguageLevel] is the language level of the project, as `getProjectLanguageLevel()` of [BaseCompilerTestCase] gives it.
 */
@TestOnly
@JvmOverloads
fun compilerTestFixture(projectLanguageLevel: LanguageLevel = LanguageLevel.JDK_1_8): TestFixture<CompilerTestFixture> =
  testFixture("compiler") { context ->
    val extensionContext = context.extensionContext
    val projectName = FileUtil.sanitizeFileName(extensionContext.requiredTestMethod.name, false)
    val tempRoot = tempPathFixture().init()
    val projectFile = testFixture("compilerProjectFile") {
      initialized(tempRoot.resolve(projectName + ProjectFileType.DOT_DEFAULT_EXTENSION)) {}
    }
    // RecompileAfterVfsChangesTest fails when the component store loads the project
    val openProjectTask = OpenProjectTaskBuilder().projectName(projectName).componentStoreLoadingEnabled(false).build()
    val project = projectFixture(projectFile, openProjectTask, openAfterCreation = true).init()
    val fixture = CompilerTestFixture(project, extensionContext.requiredTestClass, tempRoot)
    try {
      fixture.setUp(projectLanguageLevel)
    }
    catch (e: Throwable) {
      runCatching { fixture.tearDown() }.exceptionOrNull()?.let { e.addSuppressed(it) }
      throw e
    }
    initialized(fixture) {
      fixture.tearDown()
    }
  }

/**
 * A heavy project for a real JPS build, as [BaseCompilerTestCase] gives it.
 *
 * The project is an `.ipr` project with the name of the test method, and it has no main module.
 * The internal JDK is the JDK of each module that [addModule] creates. The project output is `<project dir>/out`.
 * The external compiler is on during the test.
 *
 * The members run on the test thread. A member moves to the EDT only for a call that needs it.
 * A build waits off the EDT, and then the fixture runs the events that the build put in the EDT queue.
 */
@TestOnly
class CompilerTestFixture internal constructor(val project: Project, private val testClass: Class<*>, private val tempRoot: Path) {
  /**
   * The disposable of the test. The fixture disposes it after the test, before the project closes.
   */
  val testRootDisposable: Disposable = Disposer.newDisposable("CompilerTestFixture")

  private val modulesToDispose = ArrayList<Module>()

  /**
   * The artifact helpers over [project]. The fixture does not run the setup of [ArtifactsTestFixture],
   * so the language level and the JDK of the project stay. Create the modules with [addModule].
   */
  val artifacts: ArtifactsTestFixture by lazy { ArtifactsTestFixture(project) }

  /**
   * The JDK of the project modules: the internal JDK.
   */
  val testProjectJdk: Sdk
    get() = JavaAwareProjectJdkTableImpl.getInstanceEx().internalJdk

  val artifactManager: ArtifactManager
    get() = ArtifactManager.getInstance(project)

  val compilerManager: CompilerManager
    get() = CompilerManager.getInstance(project)

  val projectBasePath: String
    get() = project.basePath!!

  val projectBaseDir: VirtualFile
    get() = HeavyTestHelper.getOrCreateProjectBaseDir(project)

  internal fun setUp(projectLanguageLevel: LanguageLevel) {
    val jdk = testProjectJdk
    val jdkTable = ProjectJdkTable.getInstance()
    if (jdkTable.allJdks.none { it === jdk }) {
      WriteAction.runAndWait<RuntimeException> { jdkTable.addJdk(jdk, project) }
    }
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    WriteAction.runAndWait<RuntimeException> {
      CompilerProjectExtension.getInstance(project)!!.compilerOutputUrl = "file://${project.basePath}/out"
    }
    IdeaTestUtil.setProjectLanguageLevel(project, projectLanguageLevel)
    CompilerBuildTestUtil.enableExternalCompiler()
    WorkspaceModelCacheImpl.forceEnableCaching(testRootDisposable)
  }

  internal fun tearDown() {
    runAll(
      { deleteArtifactOutputs() },
      { CompilerBuildTestUtil.disableExternalCompiler(project) },
      { disposeModules() },
      { runInEdtAndWait { Disposer.dispose(testRootDisposable) } },
    )
  }

  private fun deleteArtifactOutputs() {
    for (artifact in runReadActionBlocking { artifactManager.artifacts }) {
      val outputPath = artifact.outputPath
      if (!outputPath.isNullOrEmpty()) {
        FileUtil.delete(File(FileUtil.toSystemDependentName(outputPath)))
      }
    }
  }

  private fun disposeModules() {
    if (modulesToDispose.isEmpty()) {
      return
    }
    WriteAction.runAndWait<RuntimeException> {
      val moduleManager = ModuleManager.getInstance(project)
      for (module in modulesToDispose) {
        if (moduleManager.findModuleByName(module.name) != null) {
          moduleManager.disposeModule(module)
        }
      }
    }
    modulesToDispose.clear()
  }

  /**
   * Clears the state of the build manager for the project, so that the next build scans the files again.
   */
  fun forceFSRescan() {
    BuildManager.getInstance().clearState(project)
  }

  /**
   * Copies the directory [relativePath] under the home of the test class to the project directory.
   */
  fun copyToProject(relativePath: String) {
    val dir = File(PathManagerEx.getHomePath(testClass), relativePath)
    require(dir.exists()) { "Cannot find file '$relativePath' under '${PathManagerEx.getHomePath(testClass)}' directory" }
    val target = File(FileUtil.toSystemDependentName(projectBasePath))
    FileUtil.copyDir(dir, target)
    WriteAction.runAndWait<RuntimeException> {
      val virtualDir = StandardFileSystems.local().refreshAndFindFileByPath(target.absolutePath)
                       ?: throw AssertionError("${target.absolutePath} not found")
      virtualDir.refresh(false, true)
    }
  }

  /**
   * Creates a Java module with the file `<project dir>/<moduleName>.iml`, the internal JDK and an optional source root.
   */
  fun addModule(moduleName: String, sourceRoot: VirtualFile?): Module = addModule(moduleName, sourceRoot, null, null)

  fun addModule(moduleName: String, sourceRoot: VirtualFile?, testRoot: VirtualFile?, resourceRoot: VirtualFile?): Module =
    WriteAction.computeAndWait<Module, RuntimeException> {
      val module = createModule(moduleName)
      if (sourceRoot != null) {
        PsiTestUtil.addSourceContentToRoots(module, sourceRoot, false)
      }
      if (testRoot != null) {
        PsiTestUtil.addSourceContentToRoots(module, testRoot, true)
      }
      if (resourceRoot != null) {
        PsiTestUtil.addResourceContentToRoots(module, resourceRoot, false)
      }
      ModuleRootModificationUtil.setModuleSdk(module, testProjectJdk)
      module
    }

  /**
   * Creates a Java module with the file `<project dir>/<moduleName>.iml`, with no root and no JDK. The module closes with the project.
   */
  fun createModule(moduleName: String): Module {
    val moduleFile = projectBaseDir.toNioPath().resolve(moduleName + ModuleFileType.DOT_DEFAULT_EXTENSION)
    return WriteAction.computeAndWait<Module, RuntimeException> {
      val module = ModuleManager.getInstance(project).newModule(FileUtil.toSystemIndependentName(moduleFile.toString()),
                                                                JavaModuleType.getModuleType().id)
      module.moduleFile
      module
    }
  }

  /**
   * Loads the module file [modulePath] into the project. The fixture disposes the module after the test.
   */
  fun loadModule(modulePath: Path): Module {
    val module = WriteAction.computeAndWait<Module, Exception> { ModuleManager.getInstance(project).loadModule(modulePath) }
    modulesToDispose.add(module)
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    return module
  }

  /** Creates an empty file under the project directory. */
  fun createFile(path: String): VirtualFile = createFile(path, "")

  fun createFile(path: String, text: String): VirtualFile = VfsTestUtil.createFile(projectBaseDir, path, text)

  /**
   * Creates a new directory in the temporary directory of the test. The name starts with [prefix].
   */
  fun createTempDir(prefix: String): File = Files.createTempDirectory(tempRoot, prefix).toFile()

  /**
   * Creates a new directory in the temporary directory of the test, and returns its virtual file.
   */
  fun createTempVirtualDir(): VirtualFile {
    val dir = Files.createTempDirectory(tempRoot, "dir")
    return checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir)) { dir.toString() }
  }

  fun make(vararg artifacts: Artifact): CompilationLog =
    make(ArtifactCompileScope.createArtifactsScope(project, artifacts.asList()))

  fun recompile(vararg artifacts: Artifact): CompilationLog =
    make(ArtifactCompileScope.createArtifactsScope(project, artifacts.asList(), true))

  fun make(vararg modules: Module): CompilationLog = make(false, false, *modules)

  fun makeWithDependencies(includeRuntimeDependencies: Boolean, vararg modules: Module): CompilationLog =
    make(true, includeRuntimeDependencies, *modules)

  private fun make(includeDependentModules: Boolean, includeRuntimeDependencies: Boolean, vararg modules: Module): CompilationLog =
    make(compilerManager.createModulesCompileScope(modules, includeDependentModules, includeRuntimeDependencies))

  fun recompile(vararg modules: Module): CompilationLog = compile(compilerManager.createModulesCompileScope(modules, false), true)

  /**
   * Builds all the artifacts of the project.
   */
  fun compileProject(): CompilationLog = make(*runReadActionBlocking { artifactManager.artifacts })

  fun buildAllModules(): CompilationLog = make(compilerManager.createProjectCompileScope(project))

  fun assertModulesUpToDate() {
    val upToDate = compilerManager.isUpToDate(compilerManager.createProjectCompileScope(project))
    if (!upToDate) {
      throw AssertionError("Modules are not up to date")
    }
  }

  fun compile(force: Boolean, vararg files: VirtualFile): CompilationLog = compile(compilerManager.createFilesCompileScope(files), force)

  fun make(scope: CompileScope): CompilationLog = compile(scope, false)

  fun compile(scope: CompileScope, forceCompile: Boolean): CompilationLog = compile(scope, forceCompile, false)

  fun compile(scope: CompileScope, forceCompile: Boolean, errorsExpected: Boolean): CompilationLog =
    compile(errorsExpected) { callback ->
      if (forceCompile) {
        compilerManager.compile(scope, callback)
      }
      else {
        compilerManager.make(scope, callback)
      }
    }

  fun rebuild(): CompilationLog = compile(false) { callback -> compilerManager.rebuild(callback) }

  /**
   * Starts a build with [action] on the EDT, and waits for its end off the EDT.
   * The build must have errors when [errorsExpected] is `true`, and no errors otherwise.
   */
  fun compile(errorsExpected: Boolean, action: Consumer<in CompileStatusNotification>): CompilationLog {
    val log = compile(action)
    if (errorsExpected && log.errors.isEmpty()) {
      throw AssertionError("compilation finished without errors")
    }
    else if (!errorsExpected && log.errors.isNotEmpty()) {
      throw AssertionError("compilation finished with errors: ${log.errors.contentToString()}")
    }
    return log
  }

  private fun compile(action: Consumer<in CompileStatusNotification>): CompilationLog {
    var result: CompilationLog? = null
    val semaphore = Semaphore()
    semaphore.down()
    val generatedFilePaths = ArrayList<String>()
    project.messageBus.connect(testRootDisposable).subscribe(CompilerTopics.COMPILATION_STATUS, object : CompilationStatusListener {
      override fun fileGenerated(outputRoot: String, relativePath: String) {
        generatedFilePaths.add(relativePath)
      }
    })

    PlatformTestUtil.saveProject(project)
    runInEdtAndWait { CompilerTestUtil.saveApplicationSettings() }
    TestLoggerFactory.publishArtifactIfTestFails(Path.of(PathManager.getOptionsPath()), "config-before-compilation")
    runInEdtAndWait { saveWorkspaceModelCaches(project) }
    runInEdtAndWait {
      CompilerTester.enableDebugLogging()
      action.accept(object : CompileStatusNotification {
        override fun finished(aborted: Boolean, errors: Int, warnings: Int, compileContext: CompileContext) {
          try {
            if (aborted) {
              throw AssertionError("compilation aborted")
            }
            val status = CompileDriver.getExternalBuildExitStatus(compileContext)
            result = CompilationLog(status == ExitStatus.UP_TO_DATE,
                                    generatedFilePaths,
                                    compileContext.getMessages(CompilerMessageCategory.ERROR),
                                    compileContext.getMessages(CompilerMessageCategory.WARNING))
          }
          finally {
            semaphore.up()
          }
        }
      })
    }

    try {
      if (BuildManager.getInstance().isBuildProcessDebuggingEnabled) {
        semaphore.waitFor()
      }
      else if (!semaphore.waitFor(5 * 60 * 1000L)) {
        throw RuntimeException("timeout")
      }
      runInEdtAndWait { PlatformTestUtil.dispatchAllEventsInIdeEventQueue() }
    }
    finally {
      CompilerTester.printBuildLog()
    }
    return result!!
  }

  /**
   * Moves the time stamp of [file] 10 ms forward, so that the next build sees the file as changed.
   */
  fun changeFile(file: VirtualFile) {
    changeFile(file, null)
  }

  /**
   * Writes [newText] to [file] when it is not `null`, and moves the time stamp of [file] 10 ms forward.
   */
  fun changeFile(file: VirtualFile, newText: String?) {
    if (newText != null) {
      WriteAction.runAndWait<IOException> { LoadTextUtil.write(null, file, file, newText, -1) }
    }
    (file as NewVirtualFile).timeStamp = file.timeStamp + 10
  }

  fun deleteFile(file: VirtualFile) {
    WriteAction.runAndWait<IOException> { file.delete(this) }
  }

  companion object {
    @JvmStatic
    fun fs(): TestFileSystemBuilder = TestFileSystemItem.fs()

    @JvmStatic
    fun assertOutput(module: Module, item: TestFileSystemBuilder) {
      assertOutput(module, item, false)
    }

    @JvmStatic
    fun assertOutput(module: Module, spec: DirectoryContentSpec) {
      getOutputDir(module, false).assertMatches(spec)
    }

    @JvmStatic
    fun assertOutput(module: Module, item: TestFileSystemBuilder, forTests: Boolean) {
      val outputDir = getOutputDir(module, forTests)
      if (!outputDir.exists()) {
        throw AssertionError("${if (forTests) "Test output" else "Output"} directory ${outputDir.absolutePath} doesn't exist")
      }
      item.build().assertDirectoryEqual(outputDir)
    }

    @JvmStatic
    fun assertNoOutput(module: Module) {
      val dir = getOutputDir(module)
      if (dir.exists()) {
        throw AssertionError("Output directory ${dir.absolutePath} does exist")
      }
    }

    @JvmStatic
    fun getOutputDir(module: Module): File = getOutputDir(module, false)

    @JvmStatic
    fun getOutputDir(module: Module, forTests: Boolean): File {
      val extension = CompilerModuleExtension.getInstance(module) ?: throw AssertionError("No compiler extension in ${module.name}")
      val outputUrl = (if (forTests) extension.compilerOutputUrlForTests else extension.compilerOutputUrl)
                      ?: throw AssertionError("${if (forTests) "Test output" else "Output"} directory for module '${module.name}' isn't specified")
      return JpsPathUtil.urlToFile(outputUrl)
    }

    @JvmStatic
    fun createFileInOutput(module: Module, fileName: String) {
      if (!File(getOutputDir(module), fileName).createNewFile()) {
        throw AssertionError("$fileName is not created")
      }
    }

    @JvmStatic
    fun createFileInOutput(artifact: Artifact, fileName: String) {
      if (!File(artifact.outputPath, fileName).createNewFile()) {
        throw AssertionError("$fileName is not created")
      }
    }

    @JvmStatic
    fun assertNoOutput(artifact: Artifact) {
      val outputPath = artifact.outputPath ?: throw AssertionError("output path not specified for ${artifact.name}")
      if (File(FileUtil.toSystemDependentName(outputPath)).exists()) {
        throw AssertionError("Output of ${artifact.name} exists")
      }
    }

    @JvmStatic
    fun assertEmptyOutput(artifact: Artifact) {
      assertOutput(artifact, fs())
    }

    @JvmStatic
    fun assertOutput(artifact: Artifact, item: TestFileSystemBuilder) {
      val outputFile = getOutputDir(artifact)
      outputFile.refresh(false, true)
      item.build().assertDirectoryEqual(VfsUtilCore.virtualToIoFile(outputFile))
    }

    @JvmStatic
    fun getOutputDir(artifact: Artifact): VirtualFile {
      val output = artifact.outputPath ?: throw AssertionError("output path not specified for ${artifact.name}")
      return StandardFileSystems.local().refreshAndFindFileByPath(output) ?: throw AssertionError("output file not found $output")
    }
  }
}
