// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.actions

import com.intellij.application.options.CodeStyle
import com.intellij.application.options.codeStyle.cache.CodeStyleCachingService
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.formatting.service.CoreFormattingService
import com.intellij.formatting.service.FormattingServiceUtil
import com.intellij.formatting.service.structuredAsyncDocumentFormattingScope
import com.intellij.lang.LanguageFormatting
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationBundle
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.command.UndoConfirmationPolicy
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.SelectionModel
import com.intellij.openapi.module.Module
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.blockingContextToIndicator
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.openapi.progress.impl.CoreProgressManager
import com.intellij.openapi.progress.impl.updateFromFlow
import com.intellij.openapi.progress.runBlockingCancellable
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.calcRelativeToProjectPath
import com.intellij.openapi.project.isProjectOrWorkspaceFile
import com.intellij.openapi.roots.GeneratedSourcesFilter.Companion.isGeneratedSourceByAnyFilter
import com.intellij.openapi.util.EmptyRunnable
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.Predicates
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.registry.RegistryManager
import com.intellij.openapi.vfs.ReadonlyStatusHandler
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileFilter
import com.intellij.openapi.vfs.findPsiFile
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.platform.ide.progress.withModalProgress
import com.intellij.platform.util.progress.RawProgressReporter
import com.intellij.platform.util.progress.createProgressPipe
import com.intellij.platform.util.progress.reportRawProgress
import com.intellij.platform.util.progress.withProgressText
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.codeStyle.CodeStyleSettings
import com.intellij.psi.util.PsiUtilCore
import com.intellij.util.IncorrectOperationException
import com.intellij.util.application
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.concurrency.annotations.RequiresBlockingContext
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.intellij.util.concurrency.annotations.RequiresWriteLock
import com.intellij.util.diff.FilesTooBigForDiffException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.annotations.ApiStatus
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Predicate
import kotlin.time.Duration.Companion.seconds

abstract class AbstractLayoutCodeProcessor internal constructor(
  project: Project,
  private val target: LayoutCodeTarget,
  private val progressText: @NlsContexts.ProgressText String,
  final override val writeCommandName: @NlsContexts.Command String,
  private var processChangedTextOnly: Boolean,
  private val fileFilters: MutableList<VirtualFileFilter>,
) : LayoutCodeProcessor {
  private var postRunnable: Runnable? = null
  private var processAllFilesAsSingleUndoStep = true

  @JvmField
  protected var myPreviousCodeProcessor: AbstractLayoutCodeProcessor? = null

  @JvmField
  protected val myProject: Project = project

  var infoCollector: LayoutCodeInfoCollector? = null
    private set

  private fun getCoroutineScope() = myProject.service<AbstractLayoutCodeProcessorScope>().cs

  // region Constructors
  internal constructor(
    project: Project,
    target: LayoutCodeTarget,
    progressText: @NlsContexts.ProgressText String,
    commandName: @NlsContexts.Command String,
    processChangedTextOnly: Boolean,
  ) : this(
    project,
    target,
    progressText,
    commandName,
    processChangedTextOnly,
    fileFilters = ArrayList()
  )

  protected constructor(
    project: Project,
    commandName: @NlsContexts.Command String,
    progressText: @NlsContexts.ProgressText String,
    processChangedTextOnly: Boolean,
  ) : this(
    project,
    ProjectTarget,
    progressText,
    commandName,
    processChangedTextOnly
  )

  protected constructor(
    previous: AbstractLayoutCodeProcessor,
    commandName: @NlsContexts.Command String,
    progressText: @NlsContexts.ProgressText String,
  ) : this(
    previous.myProject,
    previous.target,
    progressText,
    commandName,
    previous.processChangedTextOnly,
    previous.fileFilters
  ) {
    myPreviousCodeProcessor = previous
    infoCollector = previous.infoCollector
  }

  protected constructor(
    project: Project,
    module: Module?,
    commandName: @NlsContexts.Command String,
    progressText: @NlsContexts.ProgressText String,
    processChangedTextOnly: Boolean,
  ) : this(
    project,
    if (module != null) ModuleTarget(module) else ProjectTarget,
    progressText,
    commandName,
    processChangedTextOnly
  )

  protected constructor(
    project: Project,
    directory: PsiDirectory,
    includeSubdirs: Boolean,
    progressText: @NlsContexts.ProgressText String,
    commandName: @NlsContexts.Command String,
    processChangedTextOnly: Boolean,
  ) : this(
    project,
    DirectoryTarget(directory, includeSubdirs),
    progressText,
    commandName,
    processChangedTextOnly
  )

  protected constructor(
    project: Project,
    psiFile: PsiFile,
    progressText: @NlsContexts.ProgressText String,
    commandName: @NlsContexts.Command String,
    processChangedTextOnly: Boolean,
  ) : this(
    project,
    SinglePsiFileTarget(psiFile),
    progressText,
    commandName,
    processChangedTextOnly
  )

  protected constructor(
    project: Project,
    files: Array<out PsiFile>,
    progressText: @NlsContexts.ProgressText String,
    commandName: @NlsContexts.Command String,
    postRunnable: Runnable?,
    processChangedTextOnly: Boolean,
  ) : this(
    project,
    PsiFilesTarget(files.toList()),
    progressText,
    commandName,
    processChangedTextOnly
  ) {
    this.postRunnable = postRunnable
  }
  // endregion

  // region Configuration
  fun setPostRunnable(postRunnable: Runnable?) {
    this.postRunnable = postRunnable
  }

  fun setCollectInfo(isCollectInfo: Boolean) {
    val newInfoCollector = if (isCollectInfo) LayoutCodeInfoCollector() else null
    getProcessorsSequence().forEach { it.infoCollector = newInfoCollector }
  }

  fun addFileFilter(filter: VirtualFileFilter) {
    fileFilters.add(filter)
  }

  fun setProcessChangedTextOnly(value: Boolean) {
    processChangedTextOnly = value
  }

  /**
   * @param singleUndoStep
   *  * if `true` then it will be possible to Undo all files processing in one shot (at least right
   * after the action, until any of the files edited further). The downside is completely that once a user edits any
   * of the files. The modal error dialog will appear: "Following files affected by this action have been already
   * changed".
   *  * if `false` then it won't be possible to Undo the action for all files in one shot, even right
   * after the action. The advantage is that the Undo chain for each file won't be broken, and it will be
   * possible to undo this action and previous changes in each file regardless of the state of other processed files.
   *
   * NB: a single undo step cannot be guaranteed if processing does not run under a modal progress.
   * `singleUndoStep == true` assigns the same groupId for all commands of the processing,
   * however, without a modal progress, other commands may interfere, thus breaking up the grouping.
   */
  fun setProcessAllFilesAsSingleUndoStep(singleUndoStep: Boolean) {
    processAllFilesAsSingleUndoStep = singleUndoStep
  }
  // endregion

  // region Processing Template Methods

  /**
   * Ensures that a given file is ready to reformatting and prepares it if necessary.
   * The returned `Callable` will be called at most once.
   *
   * Beware: it is not guaranteed to run on a BGT.
   *
   * @param psiFile                 file to process
   * @param processChangedTextOnly  flag that defines is only the changed text (in terms of VCS change) should be processed
   * @return task that triggers formatting of the given file. Returns value of that task indicates whether formatting
   * is finished correctly or not (exception occurred, user canceled formatting etc.)
   * @throws IncorrectOperationException    if unexpected exception occurred during formatting
   */
  @Throws(IncorrectOperationException::class)
  @ApiStatus.OverrideOnly
  protected open fun prepareWriteTask(psiFile: PsiFile, processChangedTextOnly: Boolean): Callable<Boolean> = throw AbstractMethodError()

  // assumes the FutureTask is in the new state.
  private fun FutureTask<Boolean>.runAndUnwrap(): Boolean {
    return try {
      run()
      get()
    }
    catch (e: ExecutionException) {
      throw checkNotNull(e.cause)
    }
  }

  /** Deprecated: The returned `FutureTask` is expected to be in a particular (i.e. new) state, so this shape invites potential misuse.
   *  Override [prepareWriteTask] and return a [Callable] instead. */
  @Throws(IncorrectOperationException::class)
  @Deprecated("This shape invites misuse, implement prepareWriteTask() instead",
              replaceWith = ReplaceWith("prepareWriteTask(psiFile, processChangedTextOnly)"))
  protected open fun prepareTask(psiFile: PsiFile, processChangedTextOnly: Boolean): FutureTask<Boolean> {
    return FutureTask(prepareWriteTask(psiFile, processChangedTextOnly))
  }

  /** Warning: Avoid overriding this function if possible, it invites incorrect use.
   *  Overriding to false:
   *  - does not always guarantee lock absence
   *  - means platform cannot guarantee [PsiFile] provided to [prepareWriteTask] is valid
   *  */
  @ApiStatus.Obsolete
  @ApiStatus.NonExtendable
  protected open fun needsReadActionToPrepareTask(): Boolean {
    return true
  }

  /**
   * Decides whether the write task returned by [prepareWriteTask] will be run under a write action.
   * The write task is executed on EDT under a Command and under WIL or WL.
   *
   * Subclasses can override this method to delegate write wrapping to a language plugin
   * (see [OptimizeImportsProcessor.isRunTaskInWriteAction], which honours
   * [com.intellij.lang.ImportOptimizer.getActionMode]).
   */
  @ApiStatus.Experimental
  @ApiStatus.OverrideOnly
  protected open fun isRunTaskInWriteAction(file: VirtualFile): Boolean = true

  @ApiStatus.Internal
  override suspend fun processFile(
    project: Project,
    file: VirtualFile,
    isProcessChangedTextOnly: Boolean,
    isAlternativeResolveAllowed: Boolean,
    commandRunner: LayoutCodeProcessor.LayoutCodeCommandRunner,
  ): Boolean {
    @Suppress("DEPRECATION")
    val writeTask = when (needsReadActionToPrepareTask()) {
      true -> readAction {
        val psiFile = file.takeIf { file.isValid }?.findPsiFile(project) ?: return@readAction null
        blockingContextToIndicator {
          withAlternativeResolveIfAllowed(isAlternativeResolveAllowed) {
            prepareTask(psiFile, isProcessChangedTextOnly)
          }
        }
      }
      false -> run {
        val psiFile = readAction { file.takeIf { file.isValid }?.findPsiFile(project) } ?: return@run null
        coroutineToIndicator {
          withAlternativeResolveIfAllowed(isAlternativeResolveAllowed) {
            prepareTask(psiFile, isProcessChangedTextOnly)
          }
        }
      }
    }
    if (writeTask == null) return true // skip file but continue processing

    val isRunInWriteAction = isRunTaskInWriteAction(file)
    return withStructuredAsyncDocumentFormatting {
      withContext(Dispatchers.EDT) {
        runPreparedWriteTaskInsideCommand(project, file, commandRunner, isRunInWriteAction) {
          writeTask.runAndUnwrap()
        }
      }
    }
  }

  @ApiStatus.Internal
  override fun processFileInEdtWa(
    project: Project,
    file: VirtualFile,
    isProcessChangedTextOnly: Boolean,
    commandRunner: LayoutCodeProcessor.LayoutCodeCommandRunner,
  ): Boolean {
    val psiFile = file.takeIf { file.isValid }?.findPsiFile(project) ?: return true

    @Suppress("DEPRECATION")
    val writeTask = prepareTask(psiFile, isProcessChangedTextOnly)
    return runPreparedWriteTaskInsideCommand(project, file, commandRunner, isRunTaskInWriteAction(file)) {
      writeTask.runAndUnwrap()
    }
  }

  // endregion

  // region Runners

  /**
   * Runs file processing.
   *
   *  - if [target] is [SinglePsiFileTarget], the processing is started and runs **asynchronously** on a background thread
   *  and shows a **background progress.**
   *    [postRunnable] is called on the EDT after the processing has completed.
   *  - if [target] is [BulkTarget], the processing runs **synchronously** blocking the calling thread, and if possible **modal progress** is shown.
   *    [postRunnable] is called on the calling thread after the processing has completed.
   *
   * @see runSuspend
   */
  open fun run() {
    if (target is SinglePsiFileTarget) {
      runProcessSingleFile(
        blocking = !CoreProgressManager.shouldKeepTasksAsynchronous(),
        schedulePostRunnableToEdt = true
      )
      return
    }
    buildProcessingTask(
      fileFilter = ::shouldBulkProcessFile,
      ensureFilesAreWritable = true,
      alternativeResolveAllowed = true
    ).start(
      blocking = true,
      handleException = { if (it !is ProcessCanceledException) throw it },
      shouldRunPostRunnable = ::isProcessingSuccess,
      schedulePostRunnableToEdt = false
    )
  }

  /**
   * Starts **asynchronous** processing and shows a **background progress**.
   *
   * [postRunnable] is called on a background thread after the processing has completed.
   *
   * @see runSuspend
   */
  fun runBackground() {
    if (target is SinglePsiFileTarget) {
      runProcessSingleFile(
        blocking = false,
        schedulePostRunnableToEdt = false
      )
      return
    }
    buildProcessingTask(
      fileFilter = ::shouldBulkProcessFile,
      ensureFilesAreWritable = true,
      alternativeResolveAllowed = true
    ).start(
      blocking = false,
      handleException = { throw it },
      shouldRunPostRunnable = { true },
      schedulePostRunnableToEdt = false
    )
  }

  /**
   * Runs file processing and shows a background or modal progress.
   *
   * [postRunnable] is **not** called after the processing has completed.
   */
  @ApiStatus.Experimental
  suspend fun runSuspend(withModalProgress: Boolean): Boolean {
    return if (withModalProgress) withModalProgress(myProject, getProgressTitle()) {
      processFiles()
    }
    else withBackgroundProgress(myProject, getProgressTitle()) {
      processFiles()
    }
  }

  /**
   * If [target] is [SinglePsiFileTarget], runs processing **synchronously** blocking the calling thread.
   * No progress window is shown by this call.
   *
   * [postRunnable] is **not** called after the processing has completed.
   */
  @Throws(IncorrectOperationException::class)
  fun runWithoutProgress() {
    if (target !is SinglePsiFileTarget) {
      return
    }
    buildProcessingTask(
      fileFilter = Predicates.alwaysTrue(),
      ensureFilesAreWritable = false,
      alternativeResolveAllowed = false
    ).processBlocking(EmptyProgressIndicator())
  }

  /**
   * Runs file processing **synchronously** blocking the calling thread.
   * No progress is shown by this call; progress is reported to [indicator].
   *
   * [postRunnable] is **not** called after the processing has completed.
   */
  fun processFilesUnderProgress(indicator: ProgressIndicator): Boolean {
    val result = defaultProcessingTask().processBlocking(indicator)
    return isProcessingSuccess(result)
  }

  /**
   * Runs file processing.
   *
   * No progress is shown by this call;
   * progress is reported to [current step][com.intellij.platform.util.progress.currentProgressStep] if fresh.
   *
   * [postRunnable] is **not** called after the processing has completed.
   */
  @ApiStatus.Experimental
  suspend fun processFiles(): Boolean {
    val result = defaultProcessingTask().process()
    return isProcessingSuccess(result)
  }

  // endregion

  private fun defaultProcessingTask(): ProcessingTask {
    return when (target) {
      is SinglePsiFileTarget ->
        buildProcessingTask(
          fileFilter = Predicates.alwaysTrue(),
          ensureFilesAreWritable = true,
          alternativeResolveAllowed = true
        )
      is BulkTarget ->
        buildProcessingTask(
          fileFilter = ::shouldBulkProcessFile,
          ensureFilesAreWritable = true,
          alternativeResolveAllowed = true
        )
    }
  }

  private fun runProcessSingleFile(blocking: Boolean, schedulePostRunnableToEdt: Boolean) {
    require(target is SinglePsiFileTarget)

    PsiUtilCore.ensureValid(target.psiFile)

    buildProcessingTask(
      fileFilter = Predicates.alwaysTrue(),
      ensureFilesAreWritable = true,
      alternativeResolveAllowed = false
    ).start(
      blocking = blocking,
      handleException = { if (it is IndexNotReadyException) LOG.warn(it) else throw it },
      shouldRunPostRunnable = { it == ProcessingTask.Result.OK || it == ProcessingTask.Result.STOPPED },
      schedulePostRunnableToEdt = schedulePostRunnableToEdt,
    )
  }

  private fun isProcessingSuccess(result: ProcessingTask.Result): Boolean {
    return result == ProcessingTask.Result.OK ||
           result == ProcessingTask.Result.NO_VIRTUAL_FILES
  }

  @RequiresEdt
  internal fun runPreparedWriteTaskInsideCommand(
    project: Project,
    file: VirtualFile,
    commandRunner: LayoutCodeProcessor.LayoutCodeCommandRunner,
    startWriteAction: Boolean,
    write: () -> Boolean,
  ): Boolean {
    var result: Boolean? = null
    val capturingResult = Runnable {
      result = handleWriteTaskExceptions(file, write)
    }
    val interceptedAndWrappedInWa = Runnable {
      val interceptor = AbstractLayoutCodeProcessorWriteInterceptor.getInstance()
      if (!startWriteAction) {
        interceptor.runFileWrite(capturingResult, project, writeCommandName)
      }
      else runWriteAction {
        interceptor.runFileWrite(capturingResult, project, writeCommandName)
      }
    }
    commandRunner.runCommand(interceptedAndWrappedInWa)
    return result ?: run {
      LOG.error("Write task was never executed and returned normally")
      false
    }
  }

  internal fun handleWriteTaskExceptions(file: VirtualFile, write: () -> Boolean): Boolean {
    try {
      return write()
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      if (e is IndexNotReadyException) {
        LOG.warn(e)
        return true
      }
      LOG.error("Got unexpected exception during formatting $file", e)
      return true
    }
  }

  internal fun <T> withAlternativeResolveIfAllowed(isAllowed: Boolean, action: () -> T): T {
    if (!isAllowed) return action()
    return DumbService.getInstance(myProject).withAlternativeResolveEnabled {
      action()
    }
  }

  private fun buildProcessingTask(
    fileFilter: Predicate<VirtualFile>,
    ensureFilesAreWritable: Boolean,
    alternativeResolveAllowed: Boolean,
  ) = ProcessingTask(
    myProject,
    target,
    processChangedTextOnly,
    getAllProcessors(),
    fileFilter,
    processAllFilesAsSingleUndoStep,
    ensureFilesAreWritable,
    alternativeResolveAllowed,
  )

  /** Runs the processing task blocking the calling thread
   *
   * @param indicator Progress indicator to report progress to.
   * If `null`, a modal progress window is shown and progress is reported to it.
   */
  private fun ProcessingTask.processBlocking(indicator: ProgressIndicator?): ProcessingTask.Result {
    val app = application
    val task = this
    return when {
      !app.isDispatchThread -> {
        check(!app.isWriteAccessAllowed) { "Must not execute in a background write action." }
        runBlockingMaybeCancellable {
          when (indicator) {
            null -> withModalProgress(myProject, getProgressTitle()) {
              task.process()
            }
            else -> reportProgressToIndicator(indicator) {
              task.process()
            }
          }
        }
      }
      app.isWriteAccessAllowed -> {
        // cannot run modal progress inside a WA
        val indicator = indicator ?: EmptyProgressIndicator()
        task.processInEdtWa(indicator.toRawProgressReporter())
      }
      else -> {
        ThreadingAssertions.assertWriteIntentReadAccess()
        // Here, we are blocking EDT but have the opportunity to enter modal progress.
        // Modal progress over the synchronous runInEdtWa lets us avoid freezes.
        // However, we avoid freezes at the cost of ignoring the possible request to report to given indicator
        // (we instead report to the modal progress).
        runWithModalProgressBlocking(myProject, getProgressTitle()) {
          task.process()
        }
      }
    }
  }

  /**
   * @param blocking
   *   If `true`, the processing runs synchronously and under a modal progress, blocking the caller until processing is finished.
   *   If `false`, processing runs asynchronously and under a background progress, returning control to the caller immediately.
   */
  private fun ProcessingTask.doStart(blocking: Boolean, handleResult: (Result<ProcessingTask.Result>) -> Unit) {
    if (blocking) {
      val result = runCatching {
        processBlocking(null)
      }
      handleResult(result)
    }
    else getCoroutineScope().launch(ModalityState.defaultModalityState().asContextElement()) {
      val result = runCatching {
        withBackgroundProgress(project, getProgressTitle()) {
          if (target !is SinglePsiFileTarget) {
            process()
          }
          // for a background progress, progress text is shown in the status bar
          else withProgressText(getProgressTitle()) {
            process()
          }
        }
      }
      handleResult(result)
    }
  }

  /**
   * Runs the task with progress and then the post-runnable.
   * The post-runnable runs after every normal completion when [shouldRunPostRunnable] returns `true`.
   * It does not run when the processing throws; [handleException] gets the exception instead.
   *
   * @param blocking
   *   If `true`, the task runs blocking the calling thread and modal progress is shown if possible.
   *   If `false`, the task runs asynchronously and progress is shown in the status bar.
   * @param schedulePostRunnableToEdt
   *   If `true`, the [postRunnable] is scheduled to run on EDT after the task completes.
   *   If `false`, the [postRunnable] is run on that same thread/dispatcher.
   */
  private fun ProcessingTask.start(
    blocking: Boolean,
    handleException: (Throwable) -> Unit,
    shouldRunPostRunnable: (ProcessingTask.Result) -> Boolean,
    schedulePostRunnableToEdt: Boolean,
  ) {
    doStart(blocking) { result ->
      result.onFailure(handleException).onSuccess { result ->
        val postRunnable = postRunnable
        if (postRunnable == null || !shouldRunPostRunnable(result)) {
          return@onSuccess
        }

        if (!schedulePostRunnableToEdt) {
          postRunnable.run()
        }
        else getCoroutineScope().launch(Dispatchers.EDT + ModalityState.defaultModalityState().asContextElement()) {
          postRunnable.run()
        }
      }
    }
  }

  /** Used by run and runBackground */
  private fun getProgressTitle(): @NlsContexts.ProgressTitle String = getInitialProcessor().progressText

  private fun getProcessorsSequence() = generateSequence(this) { it.myPreviousCodeProcessor }
  private fun getInitialProcessor() = getProcessorsSequence().last()
  private fun getAllProcessors(): List<AbstractLayoutCodeProcessor> = getProcessorsSequence().toMutableList().also { it.reverse() }

  /** Must be called in [prepareTask], outside the prepared write task. E.g.:
   * ```
   * override fun prepareTask(psiFile: PsiFile, processChangedTextOnly: Boolean): FutureTask<Boolean> {
   *   val settings = awaitFileCodeStyleSettings(psiFile)
   *   return FutureTask<Boolean> {
   *     CodeStyle.runWithLocalSettings(myProject, settings) {
   *      ...
   *     }
   *   }
   * }
   * ```
   */
  @ApiStatus.Internal
  @RequiresBlockingContext
  protected fun awaitFileCodeStyleSettingsBlocking(psiFile: PsiFile): CodeStyleSettings {
    return if (application.isDispatchThread) {
      CodeStyle.getSettings(psiFile)
    }
    else runBlockingCancellable {
      awaitFileCodeStyleSettings(psiFile)
    }
  }

  @ApiStatus.Internal
  protected suspend fun awaitFileCodeStyleSettings(psiFile: PsiFile): CodeStyleSettings {
    // Resolve file settings outside the WriteCommandAction. CodeStyleCachedValueProvider
    // computes settings asynchronously when first requested from EDT/under a write
    // action, so a cold lookup inside the FutureTask body would return stale defaults
    // and skip .editorconfig modifiers.
    val fileSettings = AtomicReference(CodeStyle.getSettings(psiFile))

    // If settings are already being computed asynchronously for `fileToProcess`, returned settings may be stale,
    // so wait for possible concurrent computation to finish.
    val settingsComputed = CompletableDeferred<Unit>()
    CodeStyleCachingService.getInstance(myProject).scheduleWhenSettingsComputed(psiFile) {
      fileSettings.set(CodeStyle.getSettings(psiFile))
      settingsComputed.complete(Unit)
    }

    // With the current implementation of CodeStyleCachingService,
    // there is a possible race where a scheduled callback is never called.
    withTimeoutOrNull(5.seconds) {
      settingsComputed.await()
    } ?: run {
      LOG.warn("Reformat code style settings computation timed out.")
    }

    return fileSettings.get()
  }

  @RequiresReadLock(generateAssertion = false /* IJPL-115548 */)
  private fun shouldBulkProcessFile(file: VirtualFile): Boolean {
    val psiFile = file.findPsiFileSafely()

    return psiFile != null &&
           psiFile.isWritable() &&
           isFormattable(psiFile) &&
           !isProjectOrWorkspaceFile(file) &&
           !isGeneratedSourceByAnyFilter(file, myProject) &&
           isAcceptedByFileFilters(file)
  }

  @RequiresReadLock(generateAssertion = false /* IJPL-115548 */)
  private fun VirtualFile.findPsiFileSafely(): PsiFile? =
    if (!myProject.isDisposed && isValid) {
      PsiManager.getInstance(myProject).findFile(this)
    }
    else {
      null
    }

  private fun isAcceptedByFileFilters(file: VirtualFile): Boolean = fileFilters.all { it.accept(file) }

  protected fun handleFileTooBigException(logger: Logger, e: FilesTooBigForDiffException, psiFile: PsiFile) {
    logger.info("Error while calculating changed ranges for: " + psiFile.getVirtualFile(), e)
    if (!ApplicationManager.getApplication().isUnitTestMode()) {
      val group = NotificationGroupManager.getInstance().getNotificationGroup("Reformat changed text")
      val notification = group.createNotification(
        ApplicationBundle.message("reformat.changed.text.file.too.big.notification.title"),
        ApplicationBundle.message("reformat.changed.text.file.too.big.notification.text", psiFile.getName()),
        NotificationType.INFORMATION
      )
      notification.notify(psiFile.getProject())
    }
  }

  companion object {
    private val LOG = Logger.getInstance(AbstractLayoutCodeProcessor::class.java)

    @ApiStatus.Obsolete
    @JvmStatic
    protected fun emptyTask(): FutureTask<Boolean> {
      return FutureTask<Boolean>(EmptyRunnable.INSTANCE, true)
    }

    @JvmStatic
    protected fun emptyCallable(): Callable<Boolean> = Callable { true }

    private fun isFormattable(psiFile: PsiFile): Boolean {
      val formattingService = FormattingServiceUtil.findService(psiFile, true, true)
      return !(formattingService is CoreFormattingService && LanguageFormatting.INSTANCE.forContext(psiFile) == null)
    }

    internal suspend fun <R> withStructuredAsyncDocumentFormatting(block: suspend () -> R): R {
      return if (!isWaitForAsyncDocumentFormattingTasks()) {
        block()
      }
      else structuredAsyncDocumentFormattingScope {
        block()
      }
    }

    @JvmStatic
    fun getPresentablePath(project: Project, psiFile: PsiFile): @NlsSafe String {
      val file = psiFile.getVirtualFile()
      return if (file != null) calcRelativeToProjectPath(file, project) else psiFile.getName()
    }

    @JvmStatic
    protected fun getSelectedRanges(selectionModel: SelectionModel): List<TextRange> {
      return if (selectionModel.hasSelection()) {
        listOf(TextRange.create(selectionModel.selectionStart, selectionModel.selectionEnd))
      }
      else {
        emptyList()
      }
    }

    private fun isWaitForAsyncDocumentFormattingTasks(): Boolean =
      RegistryManager.getInstance().get("code.processor.wait.for.async.formatting.tasks").asBoolean()
  }
}


// @formatter:off
internal sealed interface LayoutCodeTarget

internal class            SinglePsiFileTarget(val psiFile: PsiFile) : LayoutCodeTarget

// Bulk targets skip non-content files
internal sealed interface BulkTarget : LayoutCodeTarget
internal object           ProjectTarget : BulkTarget
internal class            ModuleTarget(val module: Module) : BulkTarget
// todo: BUG! includeSubdirs is unused
internal class            DirectoryTarget(val directory: PsiDirectory, val includeSubdirs: Boolean) : BulkTarget
internal class            PsiFilesTarget(val psiFiles: List<PsiFile>) : BulkTarget
// @formatter:on


@Service(Service.Level.PROJECT)
private class AbstractLayoutCodeProcessorScope(val cs: CoroutineScope)

@ApiStatus.Internal
interface LayoutCodeProcessor {
  suspend fun processFile(
    project: Project,
    file: VirtualFile,
    isProcessChangedTextOnly: Boolean,
    isAlternativeResolveAllowed: Boolean,
    commandRunner: LayoutCodeCommandRunner,
  ): Boolean

  /**
   * A variant of [processFile] that supports the case where synchronous processing on EDT inside a write action is requested,
   * and we cannot safely enter the suspending world.
   *
   * No new implementations of this function should be introduced, it only exists for compatibility with old code.
   * New code must not start synchronous processing inside a write action.
   */
  @RequiresEdt
  @RequiresWriteLock
  fun processFileInEdtWa(
    project: Project,
    file: VirtualFile,
    isProcessChangedTextOnly: Boolean,
    commandRunner: LayoutCodeCommandRunner,
  ): Boolean = error("${this.javaClass.name} cannot be called from EDT while holding the write lock")

  val writeCommandName: @NlsContexts.Command String

  interface LayoutCodeCommandRunner {
    @RequiresEdt
    fun runCommand(runnable: Runnable)
  }
}

private class ProcessingTask(
  val project: Project,
  val target: LayoutCodeTarget,
  val isProcessChangedTextOnly: Boolean,
  val processors: List<LayoutCodeProcessor>,
  @RequiresReadLock
  val shouldProcessFile: Predicate<VirtualFile>,
  val isProcessAllFilesAsSingleUndoStep: Boolean,
  val isEnsureFilesWritable: Boolean,
  val isAlternativeResolveAllowed: Boolean,
) {
  private val undoGroupId: String = toString()

  enum class Result {
    OK,
    STOPPED,
    NO_VIRTUAL_FILES,
    NOT_WRITABLE,
  }

  suspend fun process(): Result = withContext(Dispatchers.Default) {
    reportRawProgress {
      doProcess(it)
    }
  }

  private suspend fun doProcess(reporter: RawProgressReporter): Result {
    reporter.reportPreparing()

    val files = readAction { target.collectFiles(project, isProcessChangedTextOnly) }
    if (files.isEmpty()) return Result.NO_VIRTUAL_FILES
    val totalFiles = files.size

    if (isEnsureFilesWritable &&
        withContext(Dispatchers.EDT) { !ensureFilesWritable(files) }) {
      return Result.NOT_WRITABLE
    }

    reporter.reportProcessingStart()

    for ([index, file] in files.withIndex()) {
      reporter.reportProcessingProgress(index, totalFiles)

      val presentableFilePath = readAction { shouldProcessFile(file) } ?: continue
      reporter.details(presentableFilePath)

      val groupId = getGroupId(file)
      for (processor in processors) {
        val commandRunner = getCommandRunner(processor, groupId)
        val shouldContinue = processor.processFile(project, file, isProcessChangedTextOnly, isAlternativeResolveAllowed, commandRunner)
        if (!shouldContinue) return Result.STOPPED
      }
    }
    return Result.OK
  }

  @RequiresEdt
  @RequiresWriteLock
  fun processInEdtWa(reporter: RawProgressReporter): Result {
    reporter.reportPreparing()

    val files = target.collectFiles(project, isProcessChangedTextOnly)
    if (files.isEmpty()) return Result.NO_VIRTUAL_FILES
    val totalFiles = files.size

    if (isEnsureFilesWritable &&
        !ensureFilesWritable(files)) {
      return Result.NOT_WRITABLE
    }

    reporter.reportProcessingStart()
    ProgressManager.checkCanceled()

    for ([index, file] in files.withIndex()) {
      reporter.reportProcessingProgress(index, totalFiles)

      val presentableFilePath = shouldProcessFile(file) ?: continue
      reporter.details(presentableFilePath)

      val groupId = getGroupId(file)
      for (processor in processors) {
        val commandRunner = getCommandRunner(processor, groupId)
        val shouldContinue = processor.processFileInEdtWa(project, file, isProcessChangedTextOnly, commandRunner)
        if (!shouldContinue) return Result.STOPPED
      }
    }
    return Result.OK
  }

  /** @return Presentable file path or `null` if the processing of this file should be skipped */
  @RequiresReadLock
  private fun shouldProcessFile(file: VirtualFile): @NlsSafe String? {
    if (project.isDisposed || !file.isValid) return null
    return if (shouldProcessFile.test(file)) {
      if (target is SinglePsiFileTarget) {
        ""
      }
      else {
        calcRelativeToProjectPath(file, project)
      }
    }
    else {
      null
    }
  }

  private fun getGroupId(file: VirtualFile): String {
    // Using the same groupId for several file-processing actions allows undoing [format + optimize imports + rearrange code + cleanup code] in one shot.
    // Using the same groupId for *all* processed files makes this a single undoable action for all processed files.
    // see docs for #setProcessAllFilesAsSingleUndoStep(boolean)
    return if (isProcessAllFilesAsSingleUndoStep)
      undoGroupId
    else
      undoGroupId + file.hashCode()
  }

  private fun getCommandRunner(processor: LayoutCodeProcessor, groupId: String): LayoutCodeProcessor.LayoutCodeCommandRunner {
    return object : LayoutCodeProcessor.LayoutCodeCommandRunner {
      @RequiresEdt
      override fun runCommand(runnable: Runnable) {
        CommandProcessor.getInstance().executeCommand(
          project, runnable, processor.writeCommandName, groupId,
          UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION,
          isProcessAllFilesAsSingleUndoStep
        )
      }
    }
  }

  @RequiresEdt
  private fun ensureFilesWritable(files: Collection<VirtualFile>): Boolean {
    val status = ReadonlyStatusHandler.getInstance(project).ensureFilesWritable(files)
    return !status.hasReadonlyFiles()
  }

  private fun RawProgressReporter.reportPreparing() {
    fraction(null)
    text(ApplicationBundle.message("bulk.reformat.prepare.progress.text"))
    details("")
  }

  private fun RawProgressReporter.reportProcessingStart() {
    fraction(if (target is SinglePsiFileTarget) null else 0.0)
    text(ApplicationBundle.message("bulk.reformat.process.progress.text"))
  }

  private fun RawProgressReporter.reportProcessingProgress(current: Int, total: Int) {
    fraction(if (target is SinglePsiFileTarget) null else current.toDouble() / total)
  }
}

@RequiresReadLock
private fun LayoutCodeTarget.collectFiles(project: Project, isChangedFilesOnly: Boolean): Set<VirtualFile> = when (this) {
  is SinglePsiFileTarget ->
    // FileRecursiveIterator skips non-content files, which is unexpected for SingleFileTarget, so create the set directly
    setOf(psiFile.virtualFile ?: return emptySet())
  is BulkTarget -> buildFilesIterator(project, isChangedFilesOnly).collectAll()
}

@RequiresReadLock
private fun BulkTarget.buildFilesIterator(
  project: Project,
  isChangedFilesOnly: Boolean,
): FileRecursiveIterator = when (this) {
  is PsiFilesTarget -> FileRecursiveIterator(project, this.psiFiles)
  else if isChangedFilesOnly -> {
    val dirs = when (this) {
      is DirectoryTarget -> listOf(this.directory)
      is ModuleTarget -> FileRecursiveIterator.collectModuleDirectories(this.module)
      ProjectTarget -> FileRecursiveIterator.collectProjectDirectories(project)
    }
    val files = VcsFacade.getInstance().getChangedFilesFromDirs(project, dirs)
    return FileRecursiveIterator(project, files)
  }
  else -> {
    when (this) {
      is DirectoryTarget -> FileRecursiveIterator(this.directory)
      is ModuleTarget -> FileRecursiveIterator(this.module)
      ProjectTarget -> FileRecursiveIterator(project)
    }
  }
}

private fun ProgressIndicator.toRawProgressReporter(): RawProgressReporter {
  val indicator = this
  return object : RawProgressReporter {
    override fun text(text: @NlsContexts.ProgressText String?) = indicator.setText(text)
    override fun details(details: @NlsContexts.ProgressDetails String?) = indicator.setText2(details)
    override fun fraction(fraction: Double?) {
      if (fraction == null) {
        indicator.isIndeterminate = true
      }
      else {
        indicator.isIndeterminate = false
        indicator.fraction = fraction
      }
    }
  }
}

private suspend fun <T> reportProgressToIndicator(indicator: ProgressIndicator, action: suspend CoroutineScope.() -> T): T {
  return coroutineScope {
    val pipe = createProgressPipe()
    val indicatorUpdater = launch { indicator.updateFromFlow(pipe.progressUpdates()) }
    try {
      pipe.collectProgressUpdates { action() }
    }
    finally {
      indicatorUpdater.cancel()
    }
  }
}
