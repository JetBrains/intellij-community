// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide

import com.intellij.featureStatistics.fusCollectors.LifecycleUsageTriggerCollector
import com.intellij.ide.actions.ShowLogAction
import com.intellij.ide.impl.MultipleFileOpener
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.ide.impl.ProjectUtil
import com.intellij.ide.lightEdit.LightEdit
import com.intellij.ide.lightEdit.LightEditFeatureUsagesUtil
import com.intellij.ide.lightEdit.LightEditFeatureUsagesUtil.OpenPlace
import com.intellij.ide.lightEdit.LightEditService
import com.intellij.ide.lightEdit.LightEditUtil
import com.intellij.ide.lightEdit.isClaimedByWelcomeScreenProject
import com.intellij.idea.ApplicationStartArguments
import com.intellij.notification.Notification
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ApplicationNamesInfo
import com.intellij.openapi.application.ApplicationStarter
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.fileEditor.impl.NonProjectFileWritingAccessProvider
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.BaseProjectDirectories
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.io.FileUtilRt
import com.intellij.openapi.util.text.StringUtilRt
import com.intellij.openapi.util.text.Strings
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.openapi.wm.WindowManager
import com.intellij.platform.CommandLineProjectOpenProcessor
import com.intellij.platform.CommandLineFileWait
import com.intellij.platform.COMMAND_LINE_FILE_WAIT
import com.intellij.platform.ExternalFileTargetProjectProvider
import com.intellij.platform.FolderProjectOpenProcessor
import com.intellij.platform.PlatformProjectOpenProcessor.Companion.configureToOpenDotIdeaOrCreateNewIfNotExists
import com.intellij.platform.navigateToFileFromCommandLine
import com.intellij.platform.releaseCommandLineWaitIfNotOpen
import com.intellij.platform.ide.diagnostic.startUpPerformanceReporter.FUSProjectHotStartUpMeasurer
import com.intellij.ui.AppIcon
import com.intellij.util.PlatformUtils
import com.intellij.util.io.URLUtil
import io.netty.handler.codec.http.QueryStringDecoder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.asDeferred
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import java.awt.Frame
import java.awt.Window
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.text.ParseException
import java.util.concurrent.CancellationException

object CommandLineProcessor {
  private val LOG = logger<CommandLineProcessor>()

  private const val OPTION_WAIT = "--wait"
  private const val OPTION_EDIT = "--edit"
  private const val OPTION_LINE = "--line"
  private const val OPTION_COLUMN = "--column"
  private const val OPTION_TEMP_PROJECT = "--temp-project"
  private const val OPTION_PROJECT = "--project"

  @JvmField
  val OK_FUTURE: Deferred<CliResult> = CompletableDeferred(value = CliResult.OK)

  @ApiStatus.Internal
  const val SCHEME_INTERNAL: String = "!!!internal!!!"

  @VisibleForTesting
  @ApiStatus.Internal
  suspend fun doOpenFileOrProject(file: Path, createOrOpenExistingProject: Boolean, shouldWait: Boolean): CommandLineProcessorResult {
    if (!LightEditUtil.isForceOpenInLightEditMode()) {
      val options = OpenProjectTask {
        preventIprLookup = !createOrOpenExistingProject
        if (createOrOpenExistingProject) {
          configureToOpenDotIdeaOrCreateNewIfNotExists(projectDir = file, projectToClose = null)
        }
        else {
          runConfigurators = false
          createModule = false
          useDefaultProjectAsTemplate = false
          projectRootDir = file
          processorChooser = { FolderProjectOpenProcessor() }
        }
      }
      try {
        val project = ProjectUtil.openOrImportAsync(file, options)
        // project is null, for example, when a regular file is opened
        if (project != null) {
          val future = if (shouldWait) CommandLineWaitingManager.getInstance().addHookForProject(project).asDeferred() else OK_FUTURE
          return CommandLineProcessorResult(project, future)
        }
      }
      catch (@Suppress("IncorrectCancellationExceptionHandling") _: ProcessCanceledException) {
        return CommandLineProcessorResult(IdeBundle.message("dialog.message.open.cancelled"))
      }
    }

    return doOpenFile(file, line = -1, column = -1, tempProject = false, shouldWait)
  }

  private suspend fun doOpenFile(ioFile: Path, line: Int, column: Int, tempProject: Boolean, shouldWait: Boolean): CommandLineProcessorResult {
    var projects = if (tempProject) emptyList() else ProjectManagerEx.getOpenProjects()
    if (!tempProject && projects.isEmpty() && PlatformUtils.isDataGrip()) {
      val recentProjectManager = RecentProjectsManager.getInstance()
      if (recentProjectManager.willReopenProjectOnStart() && recentProjectManager.reopenLastProjectsOnStart()) {
        projects = ProjectManagerEx.getOpenProjects()
      }
    }

    val file = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(ioFile)
    if (file == null) {
      if (LightEditUtil.isLightEditEnabled()) {
        val lightEditProject = LightEditUtil.openFile(ioFile, true)
        if (lightEditProject != null) {
          FUSProjectHotStartUpMeasurer.lightEditProjectFound()
          val future = if (shouldWait) CommandLineWaitingManager.getInstance().addHookForPath(ioFile).asDeferred() else OK_FUTURE
          return CommandLineProcessorResult(lightEditProject, future)
        }
      }
      return CommandLineProcessorResult(IdeBundle.message("dialog.message.can.not.open.file", ioFile.toString()))
    }

    // a provider can name the project of the file, and it can open one when no project is open
    val targetProject = if (tempProject || LightEditUtil.isForceOpenInLightEditMode()) {
      null
    }
    else {
      ExternalFileTargetProjectProvider.findTargetProject(ioFile)
    }

    if (targetProject == null && projects.isEmpty()) {
      val wait = if (shouldWait) CommandLineFileWait(file, CommandLineWaitingManager.getInstance().addHookForFile(file)) else null
      var opened = false
      try {
        val project = CommandLineProjectOpenProcessor.openProjectAndFile(ioFile, tempProject, OpenProjectTask {
          this.line = line
          this.column = column
          if (wait != null) {
            beforeInitTasks += { it.putUserData(COMMAND_LINE_FILE_WAIT, wait) }
          }
        }) ?: return CommandLineProcessorResult(IdeBundle.message("dialog.message.no.project.found.to.open.file.in"))
        opened = true
        return CommandLineProcessorResult(project, wait?.future?.asDeferred() ?: OK_FUTURE)
      }
      finally {
        if (!opened && wait != null) {
          CommandLineWaitingManager.getInstance().releaseHookForFile(
            file, wait.future, CliResult(1, IdeBundle.message("dialog.message.no.project.found.to.open.file.in")),
          )
        }
      }
    }

    NonProjectFileWritingAccessProvider.allowWriting(listOf(file))
    TrustedFiles.markExternallyOpened(file)
    val claimedByWelcomeScreenProject = !tempProject && isClaimedByWelcomeScreenProject(ioFile)
    val project = if (LightEditUtil.isForceOpenInLightEditMode() && !claimedByWelcomeScreenProject) {
      val project = LightEditService.getInstance().openFile(file)
      LightEditFeatureUsagesUtil.logFileOpen(project, file, OpenPlace.CommandLine)
      project
    }
    else {
      val project = targetProject ?: findBestProject(file, projects)
      val wait = if (shouldWait) CommandLineFileWait(file, CommandLineWaitingManager.getInstance().addHookForFile(file)) else null
      if (!navigateToFileFromCommandLine(project, file, line, column) && wait != null) {
        releaseCommandLineWaitIfNotOpen(wait)
      }
      return CommandLineProcessorResult(project, wait?.future?.asDeferred() ?: OK_FUTURE)
    }
    val future = if (shouldWait) CommandLineWaitingManager.getInstance().addHookForFile(file).asDeferred() else OK_FUTURE
    return CommandLineProcessorResult(project, future)
  }

  private fun findBestProject(file: VirtualFile, projects: List<Project>): Project {
    for (project in projects) {
      if (BaseProjectDirectories.getInstance(project).contains(file)) {
        return project
      }
    }

    val project = IdeFocusManager.getGlobalInstance().lastFocusedFrame?.project
    return if (project != null && !LightEdit.owns(project)) project else projects.first()
  }

  @ApiStatus.Internal
  suspend fun processProtocolCommand(rawUri: @NlsSafe String): CommandLineProcessorResult {
    LOG.info("external URI request:\n$rawUri")
    check(!ApplicationManager.getApplication().isHeadlessEnvironment) { "cannot process URI requests in a headless state" }
    val internal = rawUri.startsWith(SCHEME_INTERNAL)
    val uri = if (internal) rawUri.substring(SCHEME_INTERNAL.length) else rawUri
    val separatorStart = uri.indexOf(URLUtil.SCHEME_SEPARATOR)
    require(separatorStart >= 0) { uri }
    val scheme = uri.take(separatorStart)
    val query = uri.substring(separatorStart + URLUtil.SCHEME_SEPARATOR.length)

    val result = try {
      if (internal) processInternalProtocol(query) else processProtocol(scheme, query)
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (e: Throwable) {
      LOG.error(e)
      CommandLineProcessorResult(project = null, CliResult(0, IdeBundle.message("ide.protocol.exception", e.javaClass.simpleName, e.message)))
    }

    result.getErrorMessage()?.let { message ->
      val title = IdeBundle.message("ide.protocol.cannot.title")
      Notification("System Messages", title, Strings.escapeXmlEntities(message), NotificationType.WARNING)
        .addAction(ShowLogAction.notificationAction())
        .notify(null)
    }
    return result
  }

  private val PROTOCOL_EP_NAME = ExtensionPointName<ProtocolHandler>("com.intellij.protocolHandler")

  private suspend fun processProtocol(scheme: String, query: String): CommandLineProcessorResult {
    val handler = PROTOCOL_EP_NAME.lazySequence().find { scheme == it.scheme }
    val cliResult = handler?.process(query) ?: CliResult(0, IdeBundle.message("ide.protocol.unsupported", scheme))
    return CommandLineProcessorResult(project = null, cliResult)
  }

  private suspend fun processInternalProtocol(query: String): CommandLineProcessorResult {
    val decoder = QueryStringDecoder(query)
    if ("open" == decoder.path().trimEnd('/')) {
      val parameters = decoder.parameters()
      val fileStr = parameters["file"]?.lastOrNull()
      if (!fileStr.isNullOrBlank()) {
        val file = parseFilePath(fileStr, null)
        if (file != null) {
          val line = parameters["line"]?.lastOrNull()?.toIntOrNull() ?: -1
          val column = parameters["column"]?.lastOrNull()?.toIntOrNull() ?: -1
          val (project, _) = openFileOrProject(file, line, column, tempProject = false, shouldWait = false, lightEditMode = false)
          LifecycleUsageTriggerCollector.onProtocolOpenCommandHandled(project)
          return CommandLineProcessorResult(project, CliResult.OK)
        }
      }
    }
    return CommandLineProcessorResult(project = null, CliResult(0, IdeBundle.message("ide.protocol.internal.bad.query", query)))
  }

  suspend fun processExternalCommandLine(args: List<String>, currentDirectory: String?, focusApp: Boolean = false): CommandLineProcessorResult {
    val logMessage = StringBuilder()
    logMessage.append("External command line:").append('\n')
    logMessage.append("Dir: ").append(currentDirectory).append('\n')
    for (arg in args) logMessage.append(arg).append('\n')
    logMessage.append("-----")
    LOG.info(logMessage.toString())

    val args = ApplicationStartArguments.stripKnownArguments(args)

    if (args.isEmpty()) {
      FUSProjectHotStartUpMeasurer.noProjectFound()
      if (focusApp) {
        // A listener decides what to do under a modal dialog, so the block does not wait for the dialog to close.
        withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
          val frame = findVisibleFrame()
          if (frame == null) {
            ApplicationManager.getApplication().messageBus.syncPublisher(AppReopenRequestListener.TOPIC).appReopenRequested()
          }
          else {
            AppIcon.getInstance().requestFocus(frame)
          }
        }
      }
      return CommandLineProcessorResult(project = null, OK_FUTURE)
    }

    processApplicationStarters(args, currentDirectory)?.let { result ->
      FUSProjectHotStartUpMeasurer.reportStarterUsed()
      // app focus is up to app starter
      return CommandLineProcessorResult(project = null, result)
    }

    val result = processOpenFile(args, currentDirectory)
    if (focusApp) {
      withContext(Dispatchers.EDT) {
        when {
          result.hasError -> {
            result.showError()
          }
          result.project == null -> {
            findVisibleFrame()?.let { frame ->
              AppIcon.getInstance().requestFocus(frame)
            }
          }
          else -> {
            WindowManager.getInstance().getIdeFrame(result.project)?.let {
              AppIcon.getInstance().requestFocus(it)
            }
          }
        }
      }
    }
    return result
  }

  // find a frame to activate (assuming that the most recently created frame is the most relevant one)
  @ApiStatus.Internal
  fun findVisibleFrame(): Window? = Frame.getFrames().asList().asReversed().firstOrNull { it.isVisible }

  private suspend fun processApplicationStarters(args: List<String>, currentDirectory: String?): CliResult? {
    val command = args.first()

    val starter = ApplicationStarter.findStarter(command) ?: return null

    if (!starter.canProcessExternalCommandLine()) {
      return CliResult(1, IdeBundle.message("dialog.message.only.one.instance.can.be.run.at.time",
                                            ApplicationNamesInfo.getInstance().productName))
    }

    LOG.info("Processing command with ${starter}")
    val requiredModality = starter.requiredModality
    if (requiredModality == ApplicationStarter.NOT_IN_EDT) {
      return starter.processExternalCommandLine(args, currentDirectory)
    }

    @Suppress("ForbiddenInSuspectContextMethod")
    val modality = if (requiredModality == ApplicationStarter.ANY_MODALITY) ModalityState.any() else ModalityState.defaultModalityState()
    return withContext(Dispatchers.EDT + modality.asContextElement()) {
      starter.processExternalCommandLine(args, currentDirectory)
    }
  }

  private sealed class ParsingResult(
    val shouldWait: Boolean, // = args.contains(OPTION_WAIT),
    val lightEditMode: Boolean,
  )

  private class OpenProjectResult(
    val file: Path,
    val line: Int = -1,
    val column: Int = -1,
    val tempProject: Boolean = false,
    shouldWait: Boolean = false,
    lightEditMode: Boolean = false,
  ): ParsingResult(shouldWait, lightEditMode)

  private class NoProjectResult(
    shouldWait: Boolean = false,
    lightEditMode: Boolean = false,
  ): ParsingResult(shouldWait, lightEditMode)

  private suspend fun processOpenFile(
    args: List<String>,
    currentDirectory: String?
  ): CommandLineProcessorResult {
    val parsedArgsResult = parseArgs(args, currentDirectory)
    if (parsedArgsResult.isFailure) {
      FUSProjectHotStartUpMeasurer.noProjectFound()
      when (val e = parsedArgsResult.exceptionOrNull()) {
        is ParseException -> return CommandLineProcessorResult(IdeBundle.message("dialog.message.invalid.path", e.message))
        else -> error("Unexpected exception during parsing arguments: $e")
      }
    }

    val commands = parsedArgsResult.getOrNull()
    requireNotNull(commands) { "Parsed args result should have been checked for failure before" }

    if (commands.isEmpty()) {
      FUSProjectHotStartUpMeasurer.noProjectFound()
    }
    else if (commands.size > 1) {
      val numberOfProjects = commands.count { it is OpenProjectResult }
      val hasLightEditProject = commands.any {
        it is OpenProjectResult && it.lightEditMode ||
        it is NoProjectResult && !it.shouldWait && it.lightEditMode
      }
      FUSProjectHotStartUpMeasurer.openingMultipleProjects(false, numberOfProjects, hasLightEditProject)
    }
    else {
      when (val command = commands[0]) {
        is OpenProjectResult -> {
          if (command.lightEditMode) {
            FUSProjectHotStartUpMeasurer.lightEditProjectFound()
          }
        }
        is NoProjectResult -> {
          FUSProjectHotStartUpMeasurer.noProjectFound()
        }
      }
    }

    plainPathsOfSeveralCommands(commands)?.let { files ->
      val answer = MultipleFileOpener.openExternalFiles(files, projectToClose = null, forceOpenInNewFrame = false)
      if (answer != null) {
        return CommandLineProcessorResult(answer.project, OK_FUTURE)
      }
    }

    var result: CommandLineProcessorResult? = null
    for (command in commands) {
        result = when (command) {
          is OpenProjectResult -> {
            FUSProjectHotStartUpMeasurer.withProjectContextElement(command.file) {
              openFileOrProject(command.file, command.line, command.column, command.tempProject, command.shouldWait, command.lightEditMode)
            }
          }
          is NoProjectResult -> {
            if (command.shouldWait) {
              CommandLineProcessorResult(
                project = null,
                result = CliResult(1, IdeBundle.message("dialog.message.wait.must.be.supplied.with.file.or.project.to.wait.for"))
              )
            }
            else if (command.lightEditMode) {
              withContext(FUSProjectHotStartUpMeasurer.getContextElementWithEmptyProjectElementToPass()) {
                LightEditService.getInstance().showEditorWindow()
              }
              CommandLineProcessorResult(LightEditService.getInstance().project, OK_FUTURE)
            }
            else {
              CommandLineProcessorResult(project = null, OK_FUTURE)
            }
          }
        }
    }
    return result ?: error("Parsing result shouldn't be null at this point; args are not empty")
  }

  private fun plainPathsOfSeveralCommands(commands: List<ParsingResult>): List<Path>? {
    if (commands.size < 2) {
      return null
    }
    return commands.map { command ->
      val isPlainPath = command is OpenProjectResult &&
                        command.line == -1 && command.column == -1 &&
                        !command.tempProject && !command.shouldWait && !command.lightEditMode
      if (isPlainPath) command.file else return null
    }
  }

  @ApiStatus.Internal
  fun isSupportedOption(option: String): Boolean = option in setOf(
    OPTION_WAIT, OPTION_LINE, "-l", OPTION_COLUMN, "-c", OPTION_TEMP_PROJECT, OPTION_EDIT, "-e", OPTION_PROJECT, "-p"
  )

  // on any change, please update `isSupportedOption` accordingly
  private fun parseArgs(args: List<String>, currentDirectory: String?): Result<List<ParsingResult>> {
    val openProjectResults = mutableListOf<OpenProjectResult>()
    var line = -1
    var column = -1
    var tempProject = false
    val shouldWait = args.contains(OPTION_WAIT)
    var lightEditMode = false
    var i = 0
    while (i < args.size) {
      var arg = args[i]
      if (OPTION_WAIT == arg) {
        i++
        continue
      }
      if (arg == OPTION_LINE || arg == "-l") {
        i++
        if (i == args.size) break
        line = args[i].toIntOrNull() ?: -1
        i++
        continue
      }
      if (arg == OPTION_COLUMN || arg == "-c") {
        i++
        if (i == args.size) break
        column = args[i].toIntOrNull() ?: -1
        i++
        continue
      }
      if (arg == OPTION_TEMP_PROJECT) {
        tempProject = true
        i++
        continue
      }
      if (arg == OPTION_EDIT || arg == "-e") {
        lightEditMode = true
        i++
        continue
      }
      if (arg == OPTION_PROJECT || arg == "-p") {
        tempProject = false
        i++
        continue
      }
      if (StringUtilRt.isQuotedString(arg)) {
        arg = StringUtilRt.unquoteString(arg)
      }
      val file = parseFilePath(arg, currentDirectory) ?: return Result.failure(ParseException(arg, i))

      openProjectResults += OpenProjectResult(file, line, column, tempProject, shouldWait, lightEditMode)

      if (shouldWait) break

      column = -1
      line = column
      tempProject = false
      i++
    }

    return Result.success(openProjectResults.ifEmpty { listOf(NoProjectResult(shouldWait, lightEditMode)) })
  }

  private fun parseFilePath(path: String, currentDirectory: String?): Path? {
    try {
      // handle paths like '/file/foo\qwe'
      var file = Path.of(FileUtilRt.toSystemDependentName(path))
      if (!file.isAbsolute) {
        file = if (currentDirectory == null) file.toAbsolutePath() else Path.of(currentDirectory).resolve(file)
      }
      return file.normalize()
    }
    catch (e: InvalidPathException) {
      LOG.warn(e)
      return null
    }
  }

  private suspend fun openFileOrProject(
    file: Path,
    line: Int,
    column: Int,
    tempProject: Boolean,
    shouldWait: Boolean,
    lightEditMode: Boolean,
  ): CommandLineProcessorResult = LightEditUtil.computeWithCommandLineOptions(shouldWait, lightEditMode).use {
    val asFile = line != -1 || tempProject
    if (asFile)
      doOpenFile(file, line, column, tempProject, shouldWait)
    else
      doOpenFileOrProject(file, createOrOpenExistingProject = true, shouldWait)
  }
}
