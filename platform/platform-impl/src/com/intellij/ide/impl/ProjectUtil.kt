// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.impl

import com.intellij.CommonBundle
import com.intellij.configurationStore.ProjectStorePathManager
import com.intellij.configurationStore.saveSettings
import com.intellij.execution.wsl.WslPath.Companion.isWslUncPath
import com.intellij.featureStatistics.fusCollectors.LifecycleUsageTriggerCollector
import com.intellij.ide.GeneralLocalSettings
import com.intellij.ide.GeneralSettings
import com.intellij.ide.IdeBundle
import com.intellij.ide.RecentProjectsManager
import com.intellij.ide.SaveAndSyncHandler
import com.intellij.ide.actions.OpenFileAction
import com.intellij.ide.highlighter.ProjectFileType
import com.intellij.ide.TrustedFiles
import com.intellij.ide.welcomeScreen.WelcomeUtils
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ApplicationNamesInfo
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.writeIntentReadAction
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.diagnostic.trace
import com.intellij.openapi.fileChooser.impl.FileChooserUtil
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.startup.StartupManager
import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.SystemInfoRt
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.io.FileUtilRt
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.IdeFrame
import com.intellij.openapi.wm.ToolWindowId
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.WindowManager
import com.intellij.platform.CommandLineProjectOpenProcessor
import com.intellij.platform.ExternalFileTargetProjectProvider
import com.intellij.platform.FolderProjectOpenProcessor
import com.intellij.platform.PlatformProjectOpenProcessor
import com.intellij.platform.PlatformProjectOpenProcessor.Companion.createOptionsToOpenDotIdeaOrCreateNewIfNotExists
import com.intellij.platform.attachToProjectAsync
import com.intellij.platform.ide.diagnostic.startUpPerformanceReporter.FUSProjectHotStartUpMeasurer
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.TaskCancellation
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.project.stateStore
import com.intellij.projectImport.ProjectAttachProcessor
import com.intellij.projectImport.ProjectOpenProcessor
import com.intellij.ui.AppIcon
import com.intellij.ui.ComponentUtil
import com.intellij.util.ModalityUiUtil
import com.intellij.util.PathUtil
import com.intellij.util.PlatformUtils
import com.intellij.util.SystemProperties
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.containers.toArray
import com.intellij.util.io.basicAttributesIfExists
import com.intellij.util.ui.StartupUiUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.ApiStatus.ScheduledForRemoval
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.PropertyKey
import org.jetbrains.annotations.SystemDependent
import org.jetbrains.annotations.VisibleForTesting
import java.awt.Component
import java.awt.Frame
import java.awt.KeyboardFocusManager
import java.awt.Window
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory

private data class ProjectOpenOptionsImpl(val originalOpenProjectTask: OpenProjectTask) : ProjectOpenProcessor.ProjectOpenOptions {
  override val forceOpenInNewFrame: Boolean
    get() = originalOpenProjectTask.forceOpenInNewFrame

  override val projectToClose: Project?
    get() = originalOpenProjectTask.projectToClose
}

fun ProjectOpenProcessor.ProjectOpenOptions.toOpenProjectTask(): OpenProjectTask = when (this) {
  is ProjectOpenOptionsImpl -> originalOpenProjectTask
  else -> OpenProjectTask(forceOpenInNewFrame, projectToClose)
}

object ProjectUtil {
  private val LOG = logger<ProjectUtil>()
  private var ourProjectPath: String? = null

  private const val PROJECTS_DIR = "projects"
  private const val PROPERTY_PROJECT_PATH = "%s.project.path"

  /**
   * Returns `true` for a project that is neither the default project nor the welcome project.
   */
  @Internal
  @JvmStatic
  fun isRealProject(project: Project): Boolean = !project.isDefault && !WelcomeUtils.isWelcomeProject(project)

  @JvmStatic
  fun updateLastProjectLocation(lastProjectLocation: Path) {
    var location: Path? = lastProjectLocation
    if (Files.isRegularFile(location!!)) {
      // for directory-based project storage
      location = location.parent
    }
    if (location == null) {
      // the immediate parent of the ipr file
      return
    }

    // the candidate directory to be saved
    location = location.parent
    if (location == null) {
      return
    }
    var path = location.toString()
    path = try {
      FileUtil.resolveShortWindowsName(path)
    }
    catch (e: IOException) {
      LOG.info(e)
      return
    }
    RecentProjectsManager.getInstance().lastProjectCreationLocation = PathUtil.toSystemIndependentName(path)
  }

  @Deprecated("Use {@link ProjectManager#closeAndDispose(Project)} ",
              ReplaceWith("ProjectManager.getInstance().closeAndDispose(project)", "com.intellij.openapi.project.ProjectManager"),
              level = DeprecationLevel.ERROR)
  @JvmStatic
  fun closeAndDispose(project: Project): Boolean {
    return ProjectManager.getInstance().closeAndDispose(project)
  }

  private suspend fun guessTheBestOpenProjectTaskForPath(path: Path): OpenProjectTask {
    if (path.isDirectory()) {
      return createOptionsToOpenDotIdeaOrCreateNewIfNotExists(path, null)
    } else {
      return OpenProjectTask()
    }
  }

  @JvmStatic
  fun openOrImport(path: Path, projectToClose: Project?, forceOpenInNewFrame: Boolean): Project? {
    @Suppress("DEPRECATION")
    return runUnderModalProgressIfIsEdt {
      openOrImportAsync(path, guessTheBestOpenProjectTaskForPath(path).copy(
        projectToClose = projectToClose,
        forceOpenInNewFrame = forceOpenInNewFrame
      ))
    }
  }

  /**
   * @param path                project file path
   * @param projectToClose      currently active project
   * @param forceOpenInNewFrame forces opening in a new frame
   * @return project by path if the path was recognized as an IDEA project file or one of the project formats
   * supported by installed importers (regardless of opening/import result), `null` otherwise
   */
  @JvmStatic
  fun openOrImport(path: String, projectToClose: Project?, forceOpenInNewFrame: Boolean): Project? {
    return openOrImport(Path.of(path), projectToClose, forceOpenInNewFrame)
  }

  /**
   * Opens or imports [file], which may be either a regular file or a directory.
   *
   * See [openOrImportAsync] for the distinction between omitted [options] and an explicit [OpenProjectTask].
   */
  @JvmStatic
  @JvmOverloads
  fun openOrImport(file: Path, options: OpenProjectTask? = null): Project? {
    @Suppress("DEPRECATION")
    return runUnderModalProgressIfIsEdt {
      openOrImportAsync(file, options)
    }
  }

  /**
   * Opens or imports [file], which may be either a regular file or a directory.
   *
   * If [options] is `null`, open options are inferred from [file]. For a directory, this keeps the legacy open-or-create behavior:
   * an existing `.idea` project is opened, otherwise a directory project is opened with directory configurators enabled.
   *
   * If [options] is not `null`, it is treated as the caller's exact intent. Options that are not set explicitly
   * (e.g. null-ed [OpenProjectTask.runConfigurators] or [OpenProjectTask.projectRootDir]) may be altered by specific
   * [ProjectOpenProcessor] that handles this operation.
   *
   * Callers that need an explicit task with the same open-or-create setup as the inferred path can use
   * [createOptionsToOpenDotIdeaOrCreateNewIfNotExists]. Callers that want to open a directory literally should set
   * [OpenProjectTask.runConfigurators] to `false` and configure related flags explicitly.
   */
  suspend fun openOrImportAsync(file: Path, options: OpenProjectTask? = null): Project? {
    val actualOptions = options ?: guessTheBestOpenProjectTaskForPath(file)
    return doOpenOrImportAsync(file, actualOptions)
  }

  private suspend fun doOpenOrImportAsync(file: Path, options: OpenProjectTask): Project? {
    if (!options.forceOpenInNewFrame) {
      findAndFocusExistingProjectAsync(file)?.let {
        LOG.info("Reusing already opened project $file")
        return it
      }
    }

    var virtualFileResult: Result<VirtualFile>? = null
    for (provider in ProjectOpenProcessor.EXTENSION_POINT_NAME.lazySequence()) {
      if (!provider.isStrongProjectInfoHolder) {
        continue
      }

      // `PlatformProjectOpenProcessor` is not a strong project info holder, so there is no need to optimize (VFS not required)
      val virtualFile: VirtualFile = virtualFileResult?.getOrThrow() ?: ProjectUtilCore.getFileAndRefresh(file)?.also {
        virtualFileResult = Result.success(it)
      } ?: return null
      if (provider.canOpenProject(virtualFile)) {
        LOG.info("Opening a project at $file with strong project info holder $provider")
        return chooseProcessorAndOpenAsync(mutableListOf(provider), virtualFile, options)
      }
    }

    // `isDirectory` test here is for backward compatibility with 252: in 252, we never entered this method with regular files - only with
    // directories or project files like `.ipr` or `build.gradle`. `build.gradle` is handled standardly via `ProjectOpenProcessor`.
    // `.ipr `, however, does not have a dedicated `ProjectOpenProcessor` yet.
    // The problem here is that any regular file now has a storeDescriptor (`getStoreDescriptor` return type is non-nullable),
    // which evaluates to `regularFile.parent.resolve(".idea")`, which, if exists, pushes the IDE to open a new project
    // instead of a file in the open project. This is a tiny quick-fix for 253.
    // We should rework the project open flow to avoid this strange check here.
    val isDirectory = Files.isDirectory(file)
    if (
      (!isDirectory && file.toString().endsWith(ProjectFileType.DOT_DEFAULT_EXTENSION)) ||
      (isDirectory && isValidProjectPath(file))
    ) {
      val descriptor = withContext(Dispatchers.IO) {
        serviceAsync<ProjectStorePathManager>().getStoreDescriptor(file)
      }

      LOG.info("Opening an existing project with .idea at $file")
      // see OpenProjectTest.`open valid existing project dir with inability to attach using OpenFileAction` test about why `runConfigurators = true` is specified here
      val options = options.copy(
        runConfigurators = true,
        projectRootDir = descriptor.historicalProjectBasePath,
      )
      @Suppress("UnsafeOpenServiceCast")
      return (serviceAsync<ProjectManager>() as ProjectManagerEx).openProjectAsync(file, options)
    }

    if (!options.preventIprLookup && Files.isDirectory(file)) {
      try {
        withContext(Dispatchers.IO) {
          Files.newDirectoryStream(file)
        }.use { directoryStream ->
          for (child in directoryStream) {
            val childPath = child.toString()
            if (childPath.endsWith(ProjectFileType.DOT_DEFAULT_EXTENSION)) {
              LOG.info("Opening a project with IPR lookup at child path $childPath")
              findAndFocusExistingProjectAsync(child)?.let { return it }
              val newOptions = options.copy(
                projectRootDir = file,
                isNewProject = false,
              )
              return openProject(Path.of(childPath), newOptions)
            }
          }
        }
      }
      catch (_: IOException) {
      }
    }

    var nullableVirtualFileResult: Result<VirtualFile?>? = virtualFileResult
    val processors = computeProcessors {
      val capturedNullableVirtualFileResult = nullableVirtualFileResult
      if (capturedNullableVirtualFileResult != null) {
        capturedNullableVirtualFileResult.getOrThrow()
      }
      else {
        ProjectUtilCore.getFileAndRefresh(file).also {
          nullableVirtualFileResult = Result.success(it)
        }
      }
    }
    if (processors.isEmpty()) {
      LOG.info("No processor found for the project in $file")
      return null
    }
    LOG.info("Processors found for project in $file: ${processors.joinToString { it.name }}")

    val project: Project?
    val virtualFile = nullableVirtualFileResult?.let {
      it.getOrThrow() ?: return null
    } ?: ProjectUtilCore.getFileAndRefresh(file) ?: return null

    // isNewProject = true because for existing projects we should have exit earlier inside `if (isValidProjectPath(file))`
    project = chooseProcessorAndOpenAsync(processors, virtualFile, options.copy(isNewProject = true))
    return project?.let { postProcess(it) }
  }

  private fun computeProcessors(lazyVirtualFile: () -> VirtualFile?): MutableList<ProjectOpenProcessor> {
    val processors = ArrayList<ProjectOpenProcessor>()
    ProjectOpenProcessor.EXTENSION_POINT_NAME.forEachExtensionSafe { processor ->
      val virtualFile = lazyVirtualFile()
      if (virtualFile != null && processor.canOpenProject(virtualFile)) {
        processors.add(processor)
      }
    }
    return processors
  }

  private fun postProcess(project: Project): Project {
    StartupManager.getInstance(project).runAfterOpened {
      ModalityUiUtil.invokeLaterIfNeeded(ModalityState.nonModal(), project.disposed) {
        val toolWindow = ToolWindowManager.getInstance(project).getToolWindow(ToolWindowId.PROJECT_VIEW)
        toolWindow?.activate(null)
      }
    }
    return project
  }

  fun openProject(path: String, projectToClose: Project?, forceOpenInNewFrame: Boolean): Project? {
    return openProject(Path.of(path), options = OpenProjectTask {
      this.projectToClose = projectToClose
      this.forceOpenInNewFrame = forceOpenInNewFrame
    })
  }

  private suspend fun chooseProcessorAndOpenAsync(
    processors: MutableList<ProjectOpenProcessor>,
    virtualFile: VirtualFile,
    options: OpenProjectTask,
  ): Project? {
    val chooser = options.processorChooser
    val processor = when {
      chooser != null -> {
        LOG.info("options.openProcessorChooser will handle the open processor dilemma")
        chooser(processors) as ProjectOpenProcessor
      }
      processors.size == 1 -> {
        processors.first()
      }
      else -> {
        processors.removeIf { it is PlatformProjectOpenProcessor }
        if (processors.size == 1) {
          processors.first()
        }
        else {
          withContext(Dispatchers.EDT) {
            SelectProjectOpenProcessorDialog.showAndGetChoice(processors, virtualFile)
          } ?: return null
        }
      }
    }

    LOG.info("Using processor ${processor.name} to open the project at ${virtualFile.path}")

    try {
      return processor.openProjectAsync(virtualFile, ProjectOpenOptionsImpl(options))
    }
    catch (e: UnsupportedOperationException) {
      if (e != ProjectOpenProcessor.unimplementedOpenAsync) {
        throw e
      }
    }

    return withContext(Dispatchers.EDT) {
      // read action is not enough
      writeIntentReadAction {
        @Suppress("DEPRECATION_ERROR") // TODO: Remove as soon as everyone implement async function
        processor.doOpenProject(virtualFile, options.projectToClose, options.forceOpenInNewFrame)
      }
    }
  }

  @JvmStatic
  fun openProject(file: Path, options: OpenProjectTask): Project? {
    val fileAttributes = file.basicAttributesIfExists()
    if (fileAttributes == null) {
      Messages.showErrorDialog(IdeBundle.message("error.project.file.does.not.exist", file.toString()), CommonBundle.getErrorTitle())
      return null
    }

    findAndFocusExistingProjectForPath(file)?.let {
      return it
    }

    if (isRemotePath(file.toString()) && !RecentProjectsManager.getInstance().hasPath(FileUtil.toSystemIndependentName(file.toString()))) {
      if (!confirmLoadingFromRemotePath(file.toString(), "warning.load.project.from.share", "title.load.project.from.share")) {
        return null
      }
    }
    if (fileAttributes.isDirectory) {
      val storePathManager = ProjectStorePathManager.getInstance()
      val isKnownProject = storePathManager.testStoreDirectoryExistsForProjectRoot(file)
      if (!isKnownProject) {
        val dirPath = storePathManager.getStoreDescriptor(file)
        Messages.showErrorDialog(IdeBundle.message("error.project.file.does.not.exist", dirPath.toString()), CommonBundle.getErrorTitle())
        return null
      }
    }
    try {
      return ProjectManagerEx.getInstanceEx().openProject(file, options)
    }
    catch (e: Exception) {
      Messages.showMessageDialog(IdeBundle.message("error.cannot.load.project", e.message),
                                 IdeBundle.message("title.cannot.load.project"), Messages.getErrorIcon())
    }
    return null
  }

  fun confirmLoadingFromRemotePath(
    path: String,
    msgKey: @PropertyKey(resourceBundle = IdeBundle.BUNDLE) String,
    titleKey: @PropertyKey(resourceBundle = IdeBundle.BUNDLE) String,
  ): Boolean {
    return showYesNoDialog(IdeBundle.message(msgKey, path), titleKey)
  }

  fun showYesNoDialog(message: @Nls String, titleKey: @PropertyKey(resourceBundle = IdeBundle.BUNDLE) String): Boolean {
    return MessageDialogBuilder
      .yesNo(IdeBundle.message(titleKey), message)
      .icon(Messages.getWarningIcon())
      .ask(getActiveFrameOrWelcomeScreen())
  }

  @JvmStatic
  fun getActiveFrameOrWelcomeScreen(): Window? {
    KeyboardFocusManager.getCurrentKeyboardFocusManager().focusedWindow?.let {
      return it
    }
    return Frame.getFrames().firstOrNull { it is IdeFrame && it.isVisible }
  }

  fun isRemotePath(path: String): Boolean {
    return (path.contains("://") || path.contains("\\\\")) && !isWslUncPath(path)
  }

  fun findProject(file: Path): Project? = getOpenProjects().firstOrNull { isSameProject(file, it) }

  /** Brings the window of the open project of [file] to the front, and tells each [AlreadyOpenProjectListener]. */
  @JvmStatic
  fun findAndFocusExistingProjectForPath(file: Path): Project? {
    val project = findProject(file) ?: return null
    focusProjectWindow(project = project)
    ApplicationManager.getApplication().messageBus.syncPublisher(AlreadyOpenProjectListener.TOPIC).openRequested(project)
    return project
  }

  /**
   * Brings the window of the open project of [file] to the front, and tells each [AlreadyOpenProjectListener].
   * The search and the listeners run in the coroutine context of the caller. The window comes to the front on the EDT.
   */
  @Internal
  suspend fun findAndFocusExistingProjectAsync(file: Path): Project? {
    val project = findProject(file) ?: return null
    withContext(Dispatchers.EDT) { focusProjectWindow(project = project) }
    ApplicationManager.getApplication().messageBus.syncPublisher(AlreadyOpenProjectListener.TOPIC).openRequested(project)
    return project
  }

  /**
   * @return [GeneralSettings.OPEN_PROJECT_SAME_WINDOW] or
   * [GeneralSettings.OPEN_PROJECT_NEW_WINDOW] or
   * [GeneralSettings.OPEN_PROJECT_SAME_WINDOW_ATTACH] or
   * `-1` (when a user cancels the dialog)
   */
  @JvmOverloads
  fun confirmOpenOrAttachProject(project: Project? = null, computed: ProjectAttachProcessor? = null): Int {
    return confirmOpenOrAttachProject(project, computed, question = null)
  }

  /**
   * Asks the question of [confirmOpenOrAttachProject] with the texts of [question], see [OpenProjectTask.windowQuestion].
   * Without [question], the question has the texts of the platform.
   */
  internal fun confirmOpenOrAttachProject(project: Project?, computed: ProjectAttachProcessor?, question: OpenProjectWindowQuestion?): Int {
    var mode = GeneralSettings.getInstance().confirmOpenNewProject
    if (mode == GeneralSettings.OPEN_PROJECT_ASK) {
      if (ApplicationManager.getApplication().isUnitTestMode) return GeneralSettings.OPEN_PROJECT_NEW_WINDOW
      val processor = computed ?: ProjectAttachProcessor.getProcessor(project, null, null)
      val texts = windowQuestionTexts(project, processor, question)
      val exitCode = Messages.showDialog(
        texts.message,
        texts.title, listOfNotNull(
          IdeBundle.message("prompt.open.project.or.attach.button.this.window"),
          IdeBundle.message("prompt.open.project.or.attach.button.new.window"),
          if (processor == null) null else project?.let { processor.getActionText(it) } ?: IdeBundle.message("prompt.open.project.or.attach.button.attach"),
          CommonBundle.getCancelButtonText()
      ).toArray(emptyArray<String>()),
        processor?.defaultOptionIndex(project) ?: 0,
        Messages.getQuestionIcon(),
        ProjectNewWindowDoNotAskOption())
      mode = if (exitCode == 0) GeneralSettings.OPEN_PROJECT_SAME_WINDOW else if (exitCode == 1) GeneralSettings.OPEN_PROJECT_NEW_WINDOW else if (exitCode == 2 && processor != null) GeneralSettings.OPEN_PROJECT_SAME_WINDOW_ATTACH else -1
      if (mode != -1) {
        LifecycleUsageTriggerCollector.onProjectFrameSelected(project, mode)
      }
    }
    return mode
  }

  /**
   * The title and the message of the question about the window: the texts of [question], else the texts of the platform.
   * The platform message names the attach when [processor] offers one for [project].
   */
  @Internal
  @VisibleForTesting
  fun windowQuestionTexts(project: Project?, processor: ProjectAttachProcessor?, question: OpenProjectWindowQuestion?): OpenProjectWindowQuestion {
    if (question != null) return question
    val message = if (processor == null) {
      IdeBundle.message("prompt.open.project")
    }
    else {
      project?.let { processor.getDescription(it) } ?: IdeBundle.message("prompt.open.project.or.attach")
    }
    return OpenProjectWindowQuestion(IdeBundle.message("prompt.open.project.or.attach.title"), message)
  }

  @JvmStatic
  fun isSameProject(projectFile: Path, project: Project): Boolean {
    val projectStore = project.stateStore
    val existingBaseDirPath = projectStore.projectBasePath
    if (existingBaseDirPath.fileSystem !== projectFile.fileSystem) {
      return false
    }

    if (Files.isDirectory(projectFile)) {
      try {
        return Files.isSameFile(projectFile, existingBaseDirPath)
      }
      catch (_: IOException) {
        return false
      }
    }

    if (projectStore.directoryStorePath == null) {
      try {
        return Files.isSameFile(projectFile, projectStore.projectFilePath)
      }
      catch (_: IOException) {
        return false
      }
    }

    val storeDir = projectStore.directoryStorePath ?: return false
    if (projectFile.startsWith(storeDir)) {
      return true
    }

    val parent = projectFile.parent ?: return false
    return projectFile.fileName.toString().endsWith(ProjectFileType.DOT_DEFAULT_EXTENSION) &&
           FileUtil.pathsEqual(parent.toString(), existingBaseDirPath.toString())
  }

  /**
   * Focuses the specified project's window. If `stealFocusIfAppInactive` is `true` and corresponding logic is supported by the OS
   * (making it work on Windows requires enabling focus stealing system-wise, see [com.intellij.ui.WinFocusStealer]), the window will
   * get the focus even if another application is currently active. Otherwise, there will be some indication that the target window requires
   * user attention. Focus stealing behavior (enabled by `stealFocusIfAppInactive`) is generally not considered a proper application
   * behavior and should only be used in special cases, when we know that the user definitely expects it.
   */
  @JvmStatic
  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  fun focusProjectWindow(project: Project?, stealFocusIfAppInactive: Boolean = false) {
    LOG.trace { "focusProjectWindow: project=$project stealFocusIfAppInactive=$stealFocusIfAppInactive" }

    val frame = WindowManager.getInstance().getFrame(project) ?: run {
      LOG.trace { "focusProjectWindow: unable to get a frame for the project" }
      return
    }
    val appIsActive = getActiveWindow() != null

    LOG.trace { "focusProjectWindow: appIsActive=$appIsActive" }

    // On macOS, `j.a.Window#toFront` restores the frame if needed.
    // On X Window, restoring a minimized frame can steal focus from an active application, so we do it only when the IDE is active.
    if (SystemInfoRt.isWindows || (StartupUiUtil.isXToolkit() && appIsActive)) {
      val state = frame.extendedState
      if (state and Frame.ICONIFIED != 0) {
        frame.extendedState = state and Frame.ICONIFIED.inv()
      }
    }
    if (stealFocusIfAppInactive) {
      AppIcon.getInstance().requestFocus(frame as IdeFrame)
    }
    else {
      if (!StartupUiUtil.isXToolkit() || appIsActive) {
        // some Linux window managers allow `j.a.Window#toFront` to steal focus, so we don't call it on Linux when the IDE is inactive
        frame.toFront()
      }
      if (!SystemInfoRt.isWindows) {
        // on Windows, `j.a.Window#toFront` will request attention if needed
        AppIcon.getInstance().requestAttention(project, true)
      }
    }
  }

  @JvmStatic
  @Suppress("IO_FILE_USAGE")
  fun getBaseDir(): String {
    val defaultDirectory = GeneralLocalSettings.getInstance().defaultProjectDirectory
    if (defaultDirectory.isNotEmpty()) {
      return defaultDirectory.replace('/', java.io.File.separatorChar)
    }
    val lastProjectLocation = RecentProjectsManager.getInstance().lastProjectCreationLocation
    return lastProjectLocation?.replace('/', java.io.File.separatorChar) ?: getUserHomeProjectDir()
  }

  @JvmStatic
  @Suppress("IO_FILE_USAGE")
  fun getUserHomeProjectDir(): String {
    val directoryName = ApplicationNamesInfo.getInstance().defaultProjectDirectoryName
    return SystemProperties.getUserHome().replace('/', java.io.File.separatorChar) + java.io.File.separator + directoryName
  }

  suspend fun openOrImportFilesAsync(list: List<Path>, location: String, projectToClose: Project? = null): Project? {
    if (list.size > 1) {
      MultipleFileOpener.openExternalFiles(list, projectToClose, forceOpenInNewFrame = true)?.let { return it.project }
    }

    for (file in list) {
      FUSProjectHotStartUpMeasurer.withProjectContextElement(file) {
        openOrImportAsync(file = file, options = OpenProjectTask {
          this.projectToClose = projectToClose
          forceOpenInNewFrame = true
        })
      }?.also {
        return it
      }
    }

    var result: Project? = null
    for (file in list) {
      if (!Files.exists(file)) {
        continue
      }

      LOG.debug { "$location: open file $file" }
      // a provider can name the project of the file, and it can open one when no project is open
      val targetProject = ExternalFileTargetProjectProvider.findTargetProject(file) ?: projectToClose
      if (targetProject == null) {
        val openedProject = FUSProjectHotStartUpMeasurer.withProjectContextElement(file) {
          CommandLineProjectOpenProcessor.openProjectAndFile(file = file, tempProject = false)
        }
        if (openedProject != null) {
          if (result == null) {
            result = openedProject
          }
          else {
            FUSProjectHotStartUpMeasurer.openingMultipleProjects(false, list.size, false)
          }
        }
      }
      else {
        val virtualFile = StandardFileSystems.local().refreshAndFindFileByPath(FileUtilRt.toSystemIndependentName(file.toString()))
        if (virtualFile != null && virtualFile.isValid) {
          TrustedFiles.markExternallyOpened(virtualFile)
          OpenFileAction.openFileAsync(virtualFile, targetProject)
        }
        result = targetProject
      }
    }
    return result
  }

  //todo: merge somehow with getBaseDir
  @JvmStatic
  @Suppress("DuplicatedCode")
  fun getProjectPath(): @SystemDependent String {
    val application = ApplicationManager.getApplication()
    val fromSettings = if (application == null || application.isHeadlessEnvironment) null else GeneralLocalSettings.getInstance().defaultProjectDirectory
    if (!fromSettings.isNullOrEmpty()) {
      return PathManager.getAbsolutePath(fromSettings)
    }

    if (ourProjectPath == null) {
      val produceName = ApplicationNamesInfo.getInstance().productName.lowercase()
      val propertyName = String.format(PROPERTY_PROJECT_PATH, produceName)
      val propertyValue = System.getProperty(propertyName)
      ourProjectPath = if (propertyValue != null) {
        PathManager.getAbsolutePath(StringUtil.unquoteString(propertyValue, '\"'))
      }
      else {
        projectsDirDefault
      }
    }
    return ourProjectPath!!
  }

  private val projectsDirDefault: String
    get() = if (PlatformUtils.isDataGrip()) getUserHomeProjectDir() else PathManager.getConfigDir().resolve(PROJECTS_DIR).toString()

  fun getProjectPath(name: String): Path = Path.of(getProjectPath(), name)

  fun getProjectFile(name: String): Path? {
    val projectDir = getProjectPath(name)
    return if (service<ProjectStorePathManager>().testStoreDirectoryExistsForProjectRoot(projectDir)) projectDir else null
  }

  @JvmStatic
  @RequiresEdt
  fun openOrCreateProject(name: String, file: Path): Project? = runWithModalProgressBlocking(ModalTaskOwner.guess(), "") {
    openOrCreateProjectInner(name, file)
  }

  @JvmStatic
  fun getRootFrameForWindow(window: Window?): IdeFrame? {
    var w = window ?: return null
    while (w.owner != null) {
      w = w.owner
    }
    return w as? IdeFrame
  }

  @JvmStatic
  fun getProjectForWindow(window: Window?): Project? = getRootFrameForWindow(window)?.project

  @JvmStatic
  fun getProjectForComponent(component: Component?): Project? = getProjectForWindow(ComponentUtil.getWindow(component))

  @JvmStatic
  fun getActiveProject(): Project? = getProjectForWindow(getActiveWindow())?.takeIf { !it.isDisposed }

  @JvmStatic
  fun getOpenProjects(): Array<Project> = ProjectUtilCore.getOpenProjects()

  @Internal
  enum class FolderOpeningMode { AS_PROJECT, AS_FOLDER }

  @Internal
  @VisibleForTesting
  suspend fun openExistingDir(file: Path, mode: FolderOpeningMode, currentProject: Project?): Project? {
    val canAttach = ProjectAttachProcessor.canAttachToProject()
    val preferAttach = (
      currentProject != null &&
      canAttach &&
      (PlatformUtils.isDataGrip() && !isValidProjectPath(file))
    )
    if (preferAttach && attachToProjectAsync(projectToClose = currentProject, projectDir = file, callback = null)) {
      return null
    }

    val options = if (mode == FolderOpeningMode.AS_PROJECT) {
      createOptionsToOpenDotIdeaOrCreateNewIfNotExists(file, currentProject)
    }
    else {
      OpenProjectTask(projectToClose = currentProject).copy(
        projectRootDir = file,
        createModule = false,
        useDefaultProjectAsTemplate = false,
        runConfigurators = false,
        preventIprLookup = true,
        // suppress chooser dialog if there are other build files like Gradle or Maven
        processorChooser = { FolderProjectOpenProcessor() },
      )
    }

    val project = openOrImportAsync(file, options)

    if (!ApplicationManager.getApplication().isUnitTestMode) {
      FileChooserUtil.setLastOpenedFile(project, file)
    }
    return project
  }

  @Deprecated("Please use the suspending version to avoid FS access on an unintended thread", ReplaceWith("isValidProjectPath(file)"))
  @JvmStatic
  @JvmName("isValidProjectPath")
  fun isValidProjectPathBlocking(file: Path): Boolean {
    @Suppress("DEPRECATION")
    return ProjectUtilCore.isValidProjectPath(file)
  }

  @JvmName("isValidProjectPathAsync")
  @Internal
  suspend fun isValidProjectPath(file: Path): Boolean {
    val storePathManager = serviceAsync<ProjectStorePathManager>()
    return withContext(Dispatchers.IO) {
      storePathManager.getStoreDescriptor(file).testStoreDirectoryExistsForProjectRoot()
    }
  }

  private fun getActiveWindow(): Window? {
    val window = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow
    LOG.trace { "getActiveWindow: active window is $window" }
    return window
  }

  private suspend fun openOrCreateProjectInner(name: String, file: Path): Project? {
    val storePathManager = serviceAsync<ProjectStorePathManager>()
    val existingFile = if (storePathManager.testStoreDirectoryExistsForProjectRoot(file)) file else null
    @Suppress("UnsafeOpenServiceCast")
    val projectManager = serviceAsync<ProjectManager>() as ProjectManagerEx
    if (existingFile != null) {
      for (p in projectManager.openProjects) {
        if (isSameProject(existingFile, p)) {
          withContext(Dispatchers.EDT) { focusProjectWindow(project = p, stealFocusIfAppInactive = false) }
          return p
        }
      }
      return projectManager.openProjectAsync(existingFile, OpenProjectTask { runConfigurators = true })
    }

    val created = try {
      withContext(Dispatchers.IO) {
        Files.notExists(file) && Files.createDirectories(file) != null || Files.isDirectory(file)
      }
    }
    catch (_: IOException) {
      false
    }

    if (!created) {
      return null
    }

    val newProject = projectManager.newProjectAsync(file = file, options = OpenProjectTask {
      isNewProject = true
      isProjectCreatedWithWizard = true
      runConfigurators = false //not used inside
      projectName = name
    })

    try {
      SaveAndSyncHandler.getInstance().withDisabledAutoSave {
        saveSettings(componentManager = newProject, forceSavingAllSettings = true)
      }
      PlatformProjectOpenProcessor.runDirectoryProjectConfigurators(
        projectFile = file,
        project = newProject,
        newProject = true,
        createModule = true,
      )

      return projectManager.openProjectAsync(projectIdentityFile = file, options = OpenProjectTask {
        runConfigurators = false //not used when passing project
        isProjectCreatedWithWizard = true
        project = newProject
        projectRootDir = file
      })
    }
    catch (e: Throwable) {
      edtWriteAction {
        Disposer.dispose(newProject)
      }
      throw e
    }
  }
}

@Internal
@ScheduledForRemoval
@Deprecated(
  "Use runWithModalProgressBlocking on EDT with a proper owner and title, " +
  "or runBlockingCancellable(+withBackgroundProgress with proper title) on BGT"
)
fun <T> runUnderModalProgressIfIsEdt(task: suspend CoroutineScope.() -> T): T {
  if (ApplicationManager.getApplication().isDispatchThread) {
    return runWithModalProgressBlocking(ModalTaskOwner.guess(), "", TaskCancellation.cancellable(), task)
  }
  else {
    return runBlockingMaybeCancellable(task)
  }
}

@Internal
@ScheduledForRemoval
@Deprecated(
  "Use runWithModalProgressBlocking on EDT with a proper owner and title, " +
  "or runBlockingCancellable(+withBackgroundProgress with proper title) on BGT"
)
fun <T> runUnderModalProgressIfIsEdt(project: Project, task: suspend CoroutineScope.() -> T): T {
  if (ApplicationManager.getApplication().isDispatchThread) {
    return runWithModalProgressBlocking(ModalTaskOwner.project(project), "", TaskCancellation.cancellable(), task)
  }
  else {
    return runBlockingMaybeCancellable(task)
  }
}
