// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework

import com.intellij.configurationStore.LISTEN_SCHEME_VFS_CHANGES_IN_TEST_MODE
import com.intellij.ide.highlighter.ProjectFileType
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.ide.impl.ProjectUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.AccessToken
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.application.invokeAndWaitIfNeeded
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.command.impl.UndoManagerImpl
import com.intellij.openapi.command.undo.DocumentReferenceManager
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.components.impl.stores.IProjectStore
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.ex.ProjectEx
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.project.impl.ProjectManagerImpl
import com.intellij.openapi.roots.impl.libraries.LibraryTableTracker
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.impl.VirtualFilePointerTracker
import com.intellij.platform.backend.workspace.WorkspaceEntityLifecycleSupporter
import com.intellij.platform.backend.workspace.WorkspaceModelCache
import com.intellij.platform.workspace.jps.entities.ProjectStoreDirectoryEntity
import com.intellij.project.TestProjectManager
import com.intellij.project.stateStore
import com.intellij.testFramework.common.runAll
import com.intellij.util.containers.forEachGuaranteed
import com.intellij.util.io.sanitizeFileName
import com.intellij.workspaceModel.ide.impl.WorkspaceEntityLifecycleSupporterUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.rules.ExternalResource
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import java.lang.annotation.Inherited
import java.nio.file.Files
import java.nio.file.Path
import java.util.function.Consumer

private var sharedModule: Module? = null

open class ApplicationRule : TestRule {
  companion object {
    init {
      Logger.setFactory(TestLoggerFactory::class.java)
    }
  }

  final override fun apply(base: Statement, description: Description): Statement = object : Statement() {
    override fun evaluate() {
      before(description)
      try {
        base.evaluate()
      }
      finally {
        after()
      }
    }
  }

  protected open fun before(description: Description) {
    TestApplicationManager.getInstance()
  }

  protected open fun after() { }
}

/**
 * A JUnit4 rule which runs tests inside this class with the corresponding [ApplicationManagerEx.isInStressTest] flag,
 * using [ApplicationManagerEx.runInStressTest] method.
 * Stress tests have special words in their name, see [TestFrameworkUtil.isStressTest] for details.
 *        E.g. tests `foo()`,`fooStress()` are run with `isStressTest=false`,`isStressTest=true` correspondingly.
 * Usage example:
 * ```
 * class MyTest {
 *   // run stress tests, e.g. `testStress` or 'myPerforemanceTest` with `inStressTest=true`, all other tests with `inStressTest=false`
 *   @Rule stressTestRule = new StressTestRule();
 * }
 * ```
 * For JUnit5, use the `com.intellij.testFramework.junit5.StressTestApplication` annotation instead.
 *
 * @param forceIsStressTest if specified, all tests are run with this flag regardless of their name.
 *        E.g.:
 *
 *        class MyTest {
 *          // run all tests with `inStressTest=true`
 *          @Rule stressTestRule = new StressTestRule(true);
 *        }
 */
class StressTestRule(val forceIsStressTest:Boolean?=null) : TestRule {
  override fun apply(
    base: Statement,
    description: Description,
  ): Statement {
    return object : Statement() {
      override fun evaluate() {
        val stressTest = forceIsStressTest ?: TestFrameworkUtil.isStressTest(description.methodName, description.testClass)
        ApplicationManagerEx.runInStressTest<RuntimeException>(stressTest) { base.evaluate() }
      }
    }
  }
}

/**
 * Rule should be used only and only if you open projects in a custom way in test cases and cannot use [ProjectRule].
 */
class ProjectTrackingRule : TestRule {
  override fun apply(base: Statement, description: Description): Statement = object : Statement() {
    override fun evaluate() {
      (ProjectManager.getInstance() as TestProjectManager).startTracking().use {
        base.evaluate()
      }
    }
  }
}

private class ProjectObject(
  private val runPostStartUpActivities: Boolean = false,
  private val preloadServices: Boolean = false,
  private val projectDescriptor: LightProjectDescriptor? = null,
) {
  private var sharedProject: ProjectEx? = null
  var testClassName: String? = null
  private var virtualFilePointerTracker: VirtualFilePointerTracker? = null
  private var libraryTracker: LibraryTableTracker? = null
  var projectTracker: AccessToken? = null

  fun createProject(): ProjectEx {
    val projectFile = TemporaryDirectory.generateTemporaryPath("project_${testClassName}${ProjectFileType.DOT_DEFAULT_EXTENSION}")
    val options = createTestOpenProjectOptions(runPostStartUpActivities = runPostStartUpActivities)
      .copy(preloadServices = preloadServices)
      .copy(projectName = testClassName)
    val project = (ProjectManager.getInstance() as TestProjectManager).openProject(projectFile, options) as ProjectEx
    virtualFilePointerTracker = VirtualFilePointerTracker()
    libraryTracker = LibraryTableTracker()
    return project
  }

  fun catchAndRethrow(action: () -> Unit) {
    runAll(
      action,
      { sharedProject?.let { PlatformTestUtil.forceCloseProjectWithoutSaving(it) } },
      { projectTracker?.finish() },
      { virtualFilePointerTracker?.assertPointersAreDisposed() },
      { libraryTracker?.assertDisposed() },
      {
        sharedProject = null
        sharedModule = null
      },
    )
  }

  val projectIfOpened: ProjectEx?
    get() = sharedProject

  val project: ProjectEx
    get() {
      var result = sharedProject
      if (result == null) {
        synchronized(this) {
          result = sharedProject
          if (result == null) {
            result = createProject()
            sharedProject = result
          }
        }
      }
      return result!!
    }

  val module: Module
    get() {
      var result = sharedModule
      if (result == null) {
        runInEdtAndWait {
          (projectDescriptor ?: LightProjectDescriptor()).setUpProject(project, object : LightProjectDescriptor.SetupHandler {
            override fun moduleCreated(module: Module) {
              result = module
              sharedModule = module
            }
          })
        }
      }
      return result!!
    }
}

class ProjectRule(
  private val runPostStartUpActivities: Boolean = false,
  preloadServices: Boolean = false,
  projectDescriptor: LightProjectDescriptor? = null,
) : ApplicationRule() {
  companion object {
    @JvmStatic
    fun withRunningStartUpActivities(): ProjectRule = ProjectRule(runPostStartUpActivities = true)
  }

  private val projectObject = ProjectObject(runPostStartUpActivities, preloadServices, projectDescriptor)

  override fun before(description: Description) {
    super.before(description)

    projectObject.testClassName = sanitizeFileName(description.className.substringAfterLast('.'))
    projectObject.projectTracker = (ProjectManager.getInstance() as TestProjectManager).startTracking()
  }

  override fun after() {
    projectObject.catchAndRethrow {
      super.after()
    }
  }

  val projectIfOpened: ProjectEx?
    get() = projectObject.projectIfOpened
  val project: ProjectEx
    get() = projectObject.project
  val module: Module
    get() = projectObject.module
}

/**
 * rules: outer, middle, inner
 * out:
 * starting outer rule
 * starting middle rule
 * starting inner rule
 * finished inner rule
 * finished middle rule
 * finished outer rule
 */
class RuleChain(vararg val rules: TestRule) : TestRule {
  override fun apply(base: Statement, description: Description): Statement {
    var statement = base
    for (i in (rules.size - 1) downTo 0) {
      statement = rules[i].apply(statement, description)
    }
    return statement
  }
}

private fun <T : Annotation> Description.getOwnOrClassAnnotation(annotationClass: Class<T>): T? =
  getAnnotation(annotationClass) ?: testClass?.getAnnotation(annotationClass)

@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
@Inherited
annotation class RunsInEdt(val writeIntent: Boolean = true)

class EdtRule : TestRule {
  override fun apply(base: Statement, description: Description): Statement {
    val annotation = description.getOwnOrClassAnnotation(RunsInEdt::class.java)
    return if (annotation == null) base else statement {
      runInEdtAndWait(annotation.writeIntent) { base.evaluate() }
    }
  }
}

class InitInspectionRule : TestRule {
  override fun apply(base: Statement, description: Description): Statement = statement { runInInitMode { base.evaluate() } }
}

inline fun statement(crossinline runnable: () -> Unit): Statement = object : Statement() {
  override fun evaluate() {
    runnable()
  }
}

/**
 * Do not optimize test load speed.
 * @see IProjectStore.isOptimiseTestLoadSpeed
 */
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
annotation class RunsInActiveStoreMode

class ActiveStoreRule(private val projectRule: ProjectRule) : TestRule {
  override fun apply(base: Statement, description: Description): Statement = when {
    description.getOwnOrClassAnnotation(RunsInActiveStoreMode::class.java) == null -> base
    else -> statement {
      projectRule.project.runInLoadComponentStateMode { base.evaluate() }
    }
  }
}

/**
 * In a test mode component state is not loaded.
 * Project or module store will load the component state if a project/module file exists.
 * So there must be a strong reason to explicitly use this method.
 */
inline fun <T> Project.runInLoadComponentStateMode(task: () -> T): T {
  val store = stateStore
  val isModeDisabled = store.isOptimiseTestLoadSpeed
  if (isModeDisabled) {
    store.isOptimiseTestLoadSpeed = false
  }
  try {
    return task()
  }
  finally {
    if (isModeDisabled) {
      store.isOptimiseTestLoadSpeed = true
    }
  }
}

/**
 * Closes a project after [action].
 */
inline fun <T> Project.useProject(save: Boolean = false, action: (Project) -> T): T {
  try {
    return action(this)
  }
  finally {
    closeProject(save)
  }
}

/**
 * Closes a project asynchronously after [action].
 */
suspend fun <T> Project.useProjectAsync(save: Boolean = false, action: suspend (Project) -> T): T {
  try {
    return action(this)
  }
  finally {
    closeProjectAsync(save)
  }
}

/**
 * Closes a project asynchronously only if [action] is failed.
 */
suspend fun Project.withProjectAsync(action: suspend (Project) -> Unit): Project {
  try {
    action(this)
  }
  catch (e: Throwable) {
    try {
      closeProjectAsync()
    }
    catch (closeException: Throwable) {
      e.addSuppressed(closeException)
    }
    throw e
  }
  return this
}

suspend fun <R> closeOpenedProjectsIfFailAsync(action: suspend () -> R): R = closeOpenedProjectsIfFailImpl({ closeProjectAsync() }, { action() })

fun <R> closeOpenedProjectsIfFail(action: () -> R): R = closeOpenedProjectsIfFailImpl({ closeProject() }, { action() })

private inline fun <R> closeOpenedProjectsIfFailImpl(closeProject: Project.() -> Unit, action: () -> R): R {
  val projectManager = ProjectManager.getInstance()
  val oldOpenedProjects = projectManager.openProjects.toHashSet()
  try {
    return action()
  }
  catch (ex: Throwable) {
    for (project in projectManager.openProjects) {
      if (project !in oldOpenedProjects) {
        try {
          project.closeProject()
        }
        catch (closeException: Throwable) {
          ex.addSuppressed(closeException)
        }
      }
    }
    throw ex
  }
}

@PublishedApi
internal fun Project.closeProject(save: Boolean = false) {
  invokeAndWaitIfNeeded {
    if (save) {
      saveWorkspaceModel()
    }
    ProjectManagerEx.getInstanceEx().forceCloseProject(project = this, save)
  }
}

suspend fun Project.closeProjectAsync(save: Boolean = false) {
  withContext(NonCancellable) {
    if (save) {
      saveWorkspaceModel()
    }
    ProjectManagerEx.getInstanceEx().forceCloseProjectAsync(project = this@closeProjectAsync, save)
  }
}

suspend fun openProjectAsync(path: Path, vararg activities: ProjectActivity): Project {
  return closeOpenedProjectsIfFailAsync {
    ProjectUtil.openOrImportAsync(path)!!
  }.withProjectAsync { project ->
    for (activity in activities) {
      activity.execute(project)
    }
  }
}
suspend fun openProjectAsync(virtualFile: VirtualFile, vararg activities: ProjectActivity): Project = openProjectAsync(virtualFile.toNioPath(), *activities)

class DisposeNonLightProjectsRule : ExternalResource() {
  override fun after() {
    val projectManager = ProjectManagerEx.getInstanceExIfCreated() ?: return
    projectManager.openProjects.forEachGuaranteed {
      if (!ProjectManagerImpl.isLight(it)) {
        ApplicationManager.getApplication().invokeAndWait {
          projectManager.forceCloseProject(it)
        }
      }
    }
  }
}

class DisposeModulesRule(private val projectRule: ProjectRule) : ExternalResource() {
  override fun after() {
    val project = projectRule.projectIfOpened ?: return
    val moduleManager = ModuleManager.getInstance(project)
    ApplicationManager.getApplication().invokeAndWait {
      moduleManager.modules.forEachGuaranteed {
        if (!it.isDisposed && it !== sharedModule) {
          moduleManager.disposeModule(it)
        }
      }
    }
  }
}

fun createProjectAndUseInLoadComponentStateMode(
  tempDirManager: TemporaryDirectory,
  directoryBased: Boolean = false,
  useDefaultProjectSettings: Boolean = true,
  task: (Project) -> Unit,
) {
  val file = tempDirManager.newPath(testProjectFileName(directoryBased), refreshVfs = true)
  openNewProjectAndUseInLoadComponentStateMode(file, useDefaultProjectSettings, task)
}

/**
 * Creates a project with a unique name in [tempDir], and runs [task] in the load component state mode.
 * [tempDir] is a directory that the test owns and deletes, for example the path of `tempPathFixture()`.
 */
fun createProjectAndUseInLoadComponentStateMode(
  tempDir: Path,
  directoryBased: Boolean = false,
  useDefaultProjectSettings: Boolean = true,
  task: (Project) -> Unit,
) {
  val file = TemporaryDirectory.generateTemporaryPath(testProjectFileName(directoryBased), tempDir)
  file.refreshVfs()
  openNewProjectAndUseInLoadComponentStateMode(file, useDefaultProjectSettings, task)
}

private fun testProjectFileName(directoryBased: Boolean): String = "test${if (directoryBased) "" else ProjectFileType.DOT_DEFAULT_EXTENSION}"

private fun openNewProjectAndUseInLoadComponentStateMode(file: Path, useDefaultProjectSettings: Boolean, task: (Project) -> Unit) {
  val options = createTestOpenProjectOptions()
  val project = ProjectManagerEx.getInstanceEx().openProject(file, options.copy(
    isNewProject = true,
    useDefaultProjectAsTemplate = useDefaultProjectSettings,
    beforeInitTasks = options.beforeInitTasks + { it.putUserData(LISTEN_SCHEME_VFS_CHANGES_IN_TEST_MODE, true) }
  ))!!
  project.useProject {
    project.runInLoadComponentStateMode {
      task(project)
    }
  }
}

suspend fun loadAndUseProjectInLoadComponentStateMode(
  tempDirManager: TemporaryDirectory,
  projectCreator: ((VirtualFile) -> Path)? = null,
  task: suspend (Project) -> Unit,
) {
  createOrLoadProject(tempDirManager, projectCreator, directoryBased = false, loadComponentState = true, task = task)
}

/**
 * Loads the project that [projectCreator] creates in a new unique subdirectory of [tempDir], and runs [task] in the load component state mode.
 * [tempDir] is a directory that the test owns and deletes, for example the path of `tempPathFixture()`.
 */
suspend fun loadAndUseProjectInLoadComponentStateMode(
  tempDir: Path,
  projectCreator: ((VirtualFile) -> Path)? = null,
  task: suspend (Project) -> Unit,
) {
  createOrLoadProject(tempDir, projectCreator, directoryBased = false, loadComponentState = true, task = task)
}

fun refreshProjectConfigDir(project: Project) {
  VirtualFileManager.getInstance().findFileByNioPath(project.stateStore.directoryStorePath!!)!!.refresh(false, true)
}

fun <T> runNonUndoableWriteAction(file: VirtualFile, runnable: () -> T): T =
  CommandProcessor.getInstance().withUndoTransparentAction().use {
    @Suppress("ForbiddenInSuspectContextMethod")
    ApplicationManager.getApplication().runWriteAction(Computable {
      val result = runnable()
      val documentReference = DocumentReferenceManager.getInstance().create(file)
      val undoManager = UndoManager.getGlobalInstance() as UndoManagerImpl
      undoManager.nonundoableActionPerformed(documentReference, false)
      result
    })
  }

suspend fun createOrLoadProject(
  tempDirManager: TemporaryDirectory,
  projectCreator: ((VirtualFile) -> Path)? = null,
  directoryBased: Boolean = true,
  loadComponentState: Boolean = false,
  useDefaultProjectSettings: Boolean = true,
  runPostStartUpActivities: Boolean = false,
  task: suspend (Project) -> Unit,
) {
  val options = createOrLoadProjectOptions(projectCreator, loadComponentState, useDefaultProjectSettings, runPostStartUpActivities)
  createOrLoadProject(tempDirManager, options, projectCreator, directoryBased, task = task)
}

/**
 * Creates a project with a unique name in [tempDir], or loads the project that [projectCreator] creates in a new unique subdirectory of [tempDir].
 * [tempDir] is a directory that the test owns and deletes, for example the path of `tempPathFixture()`.
 */
suspend fun createOrLoadProject(
  tempDir: Path,
  projectCreator: ((VirtualFile) -> Path)? = null,
  directoryBased: Boolean = true,
  loadComponentState: Boolean = false,
  useDefaultProjectSettings: Boolean = true,
  runPostStartUpActivities: Boolean = false,
  task: suspend (Project) -> Unit,
) {
  val options = createOrLoadProjectOptions(projectCreator, loadComponentState, useDefaultProjectSettings, runPostStartUpActivities)
  createOrLoadProject(tempDir, options, projectCreator, directoryBased, task = task)
}

private fun createOrLoadProjectOptions(
  projectCreator: ((VirtualFile) -> Path)?,
  loadComponentState: Boolean,
  useDefaultProjectSettings: Boolean,
  runPostStartUpActivities: Boolean,
): OpenProjectTask {
  var options = createTestOpenProjectOptions(runPostStartUpActivities).copy(
    useDefaultProjectAsTemplate = useDefaultProjectSettings,
    isNewProject = projectCreator == null,
  )
  if (loadComponentState) {
    options = options.copy(beforeInitTasks = options.beforeInitTasks + { it.putUserData(LISTEN_SCHEME_VFS_CHANGES_IN_TEST_MODE, true) })
  }
  return options
}

suspend fun createOrLoadProject(
  tempDirManager: TemporaryDirectory,
  options: OpenProjectTask,
  projectCreator: ((VirtualFile) -> Path)? = null,
  directoryBased: Boolean = true,
  loadComponentState: Boolean = false,
  task: suspend (Project) -> Unit,
) {
  val projectPath = if (projectCreator == null) {
    tempDirManager.newPath(testProjectFileName(directoryBased), refreshVfs = false)
  }
  else {
    createProjectFiles(tempDirManager.createVirtualDir(), projectCreator)
  }
  createOrLoadProject(projectPath, loadComponentState, options, task)
}

/**
 * Creates a project with a unique name in [tempDir], or loads the project that [projectCreator] creates in a new unique subdirectory of [tempDir].
 * [tempDir] is a directory that the test owns and deletes, for example the path of `tempPathFixture()`.
 */
suspend fun createOrLoadProject(
  tempDir: Path,
  options: OpenProjectTask,
  projectCreator: ((VirtualFile) -> Path)? = null,
  directoryBased: Boolean = true,
  loadComponentState: Boolean = false,
  task: suspend (Project) -> Unit,
) {
  val projectPath = if (projectCreator == null) {
    TemporaryDirectory.generateTemporaryPath(testProjectFileName(directoryBased), tempDir)
  }
  else {
    val dir = Files.createDirectories(TemporaryDirectory.generateTemporaryPath("", tempDir))
    @Suppress("SplitModeApiUsage")
    val virtualDir = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(dir) ?: throw IllegalStateException("Cannot find virtual file by $dir")
    createProjectFiles(virtualDir, projectCreator)
  }
  createOrLoadProject(projectPath, loadComponentState, options, task)
}

private suspend fun createProjectFiles(dir: VirtualFile, projectCreator: (VirtualFile) -> Path): Path {
  return withContext(Dispatchers.EDT) {
    runNonUndoableWriteAction(dir) {
      projectCreator(dir)
    }
  }
}

private fun Project.saveWorkspaceModel() {
  val workspaceModelCache = WorkspaceModelCache.getInstance(this)
  requireNotNull(workspaceModelCache) {
    "WorkspaceModelCache should be enabled explicitly if you need to save the project in tests."
  }
  workspaceModelCache.saveCacheNow()
}

private suspend fun createOrLoadProject(projectPath: Path, loadComponentState: Boolean, options: OpenProjectTask, task: suspend (Project) -> Unit) {
  ProjectManagerEx.getInstanceEx().openProjectAsync(projectPath, options)!!.useProjectAsync { project ->
    registerProjectStoreDirectory(project)
    if (loadComponentState) {
      project.runInLoadComponentStateMode {
        task(project)
      }
    }
    else {
      task(project)
    }
  }
}

/**
 * The IDE adds the store directory of a project to the workspace in `WorkspaceEntitiesLifecycleActivity`, which does not run in tests.
 * `JpsProjectModelSynchronizer` gets a change of a store file only when the file is in the workspace.
 */
private suspend fun registerProjectStoreDirectory(project: Project) {
  val supporter = WorkspaceEntityLifecycleSupporter.EP_NAME.extensionList.first { it.getEntityClass() == ProjectStoreDirectoryEntity::class.java }
  WorkspaceEntityLifecycleSupporterUtils.ensureEntitiesInWorkspaceAreAsProviderDefined(project, supporter)
}

suspend fun loadProject(projectPath: Path, beforeInit: (Project) -> Unit = {}, task: suspend (Project) -> Unit) {
  var options = createTestOpenProjectOptions()
  options = options.copy(beforeInitTasks = options.beforeInitTasks +  {
      it.putUserData(LISTEN_SCHEME_VFS_CHANGES_IN_TEST_MODE, true)
      beforeInit(it)
    }
  )
  createOrLoadProject(projectPath, loadComponentState = true, options, task)
}

/**
 * Copy files from [projectPaths] directories to a temp directory, load a project from it and pass it to [checkProject].
 */
suspend fun loadProjectAndCheckResults(
  projectPaths: List<Path>,
  tempDirectory: TemporaryDirectory,
  beforeOpen: Consumer<Project>? = null,
  checkProject: suspend (Project) -> Unit,
) {
  createOrLoadProject(tempDirectory, loadProjectOptions(beforeOpen), copyProjectFiles(projectPaths), isDirectoryBased(projectPaths),
                      loadComponentState = true, task = checkProject)
}

/**
 * Copy files from [projectPaths] directories to a new unique subdirectory of [tempDir], load a project from it and pass it to [checkProject].
 * [tempDir] is a directory that the test owns and deletes, for example the path of `tempPathFixture()`.
 */
suspend fun loadProjectAndCheckResults(
  projectPaths: List<Path>,
  tempDir: Path,
  beforeOpen: Consumer<Project>? = null,
  checkProject: suspend (Project) -> Unit,
) {
  createOrLoadProject(tempDir, loadProjectOptions(beforeOpen), copyProjectFiles(projectPaths), isDirectoryBased(projectPaths),
                      loadComponentState = true, task = checkProject)
}

private fun copyProjectFiles(projectPaths: List<Path>): (VirtualFile) -> Path {
  return fun(targetDir: VirtualFile): Path {
    val projectDir = targetDir.toNioPath()
    var projectFileName: String? = null
    for (projectPath in projectPaths) {
      val dir = if (Files.isDirectory(projectPath)) {
        projectPath
      }
      else {
        projectFileName = projectPath.fileName.toString()
        projectPath.parent
      }
      FileUtil.copyDir(dir.toFile(), projectDir.toFile())
    }
    VfsUtil.markDirtyAndRefresh(false, true, true, targetDir)
    return if (projectFileName == null) projectDir else projectDir.resolve(projectFileName)
  }
}

private fun isDirectoryBased(projectPaths: List<Path>): Boolean = projectPaths.all { Files.isDirectory(it) }

private fun loadProjectOptions(beforeOpen: Consumer<Project>?): OpenProjectTask {
  val options = createTestOpenProjectOptions(beforeOpen = beforeOpen)
  return options.copy(
    useDefaultProjectAsTemplate = false,
    isNewProject = false,
    beforeInitTasks = options.beforeInitTasks + { it.putUserData(LISTEN_SCHEME_VFS_CHANGES_IN_TEST_MODE, true) }
  )
}

open class DisposableRule : ExternalResource() {
  private var _disposable = lazy { Disposer.newDisposable() }

  val disposable: Disposable
    get() = _disposable.value


  @Suppress("ObjectLiteralToLambda")
  inline fun register(crossinline disposable: () -> Unit) {
    Disposer.register(this.disposable, object : Disposable {
      override fun dispose() {
        disposable()
      }
    })
  }

  public override fun after() {
    if (_disposable.isInitialized()) {
      Disposer.dispose(_disposable.value)
      _disposable = lazy { Disposer.newDisposable() }
    }
  }
}

class SystemPropertyRule(private val name: String, private val value: String) : ExternalResource() {
  override fun apply(base: Statement, description: Description): Statement = object: Statement() {
    override fun evaluate() {
      before()
      try {
        PlatformTestUtil.withSystemProperty<RuntimeException>(name, value) { base.evaluate() }
      }
      finally {
        after()
      }
    }
  }
}
