// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.actions

import com.intellij.CodeStyleBundle
import com.intellij.application.options.CodeStyle
import com.intellij.codeInsight.CodeInsightBundle
import com.intellij.codeInsight.CodeInsightSettings
import com.intellij.formatting.KeptLineFeedsCollector
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ReadConstraint
import com.intellij.openapi.application.constrainedReadAndWriteAction
import com.intellij.openapi.application.invokeAndWaitIfNeeded
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.SelectionModel
import com.intellij.openapi.module.Module
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.DoNotAskOption
import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.Ref
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.registry.RegistryManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.findPsiFile
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.codeStyle.CodeStyleManager
import com.intellij.psi.impl.source.codeStyle.CodeFormatterFacade
import com.intellij.psi.impl.source.codeStyle.CodeFormattingData
import com.intellij.util.IncorrectOperationException
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.concurrency.annotations.RequiresReadLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import java.util.Date
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask

@ApiStatus.NonExtendable
open class ReformatCodeProcessor : AbstractLayoutCodeProcessor {
  private val ranges: MutableList<TextRange> = ArrayList()
  private val selectionModel: SelectionModel?
  // An async formatting service changes the document after doReformat returns, so the line count waits for afterTaskCompleted.
  private var docAndTextBeforeFormatting: Pair<Document, CharSequence>? = null
  // A subclass can override prepareTask(), so it always takes the legacy path for now.
  private val isPrepareTaskPossiblyOverridden: Boolean = javaClass != ReformatCodeProcessor::class.java

  constructor(project: Project, processChangedTextOnly: Boolean) :
    super(project, getCommandName(), getProgressText(), processChangedTextOnly) {
    this.selectionModel = null
  }

  constructor(file: PsiFile, selectionModel: SelectionModel) :
    super(file.getProject(), file, getProgressText(), getCommandName(), false) {
    this.selectionModel = selectionModel
  }

  constructor(processor: AbstractLayoutCodeProcessor, selectionModel: SelectionModel) :
    super(processor, getCommandName(), getProgressText()) {
    this.selectionModel = selectionModel
  }

  constructor(processor: AbstractLayoutCodeProcessor, processChangedTextOnly: Boolean) :
    super(processor, getCommandName(), getProgressText()) {
    this.selectionModel = null
    setProcessChangedTextOnly(processChangedTextOnly)
  }

  constructor(project: Project, module: Module?, processChangedTextOnly: Boolean) :
    super(project, module, getCommandName(), getProgressText(), processChangedTextOnly) {
    this.selectionModel = null
  }

  constructor(project: Project, directory: PsiDirectory, includeSubdirs: Boolean, processChangedTextOnly: Boolean) :
    super(project, directory, includeSubdirs, getProgressText(), getCommandName(), processChangedTextOnly) {
    this.selectionModel = null
  }

  constructor(project: Project, file: PsiFile, range: TextRange?, processChangedTextOnly: Boolean) :
    super(project, file, getProgressText(), getCommandName(), processChangedTextOnly) {
    this.selectionModel = null
    if (range != null) {
      ranges.add(range)
    }
  }

  @Suppress("unused") // Used in Rider
  constructor(file: PsiFile, ranges: Array<out TextRange?>) :
    super(file.getProject(), file, getProgressText(), getCommandName(), false) {
    this.selectionModel = null
    for (range in ranges) {
      if (range != null) {
        this.ranges.add(range)
      }
    }
  }

  constructor(file: PsiFile, processChangedTextOnly: Boolean) :
    super(file.getProject(), file, getProgressText(), getCommandName(), processChangedTextOnly) {
    this.selectionModel = null
  }

  constructor(project: Project, files: Array<out PsiFile>, postRunnable: Runnable?, processChangedTextOnly: Boolean) :
    this(project, files, getCommandName(), postRunnable, processChangedTextOnly)

  constructor(
    project: Project,
    files: Array<out PsiFile>,
    @NlsContexts.Command commandName: String,
    postRunnable: Runnable?,
    processChangedTextOnly: Boolean,
  ) : super(project, files, getProgressText(), commandName, postRunnable, processChangedTextOnly) {
    this.selectionModel = null
  }

  @ApiStatus.NonExtendable
  open fun setDoNotKeepLineBreaks(file: PsiFile) {
    file.putUserData(SECOND_FORMAT_KEY, Triple(file.getModificationStamp(), Date(), ranges))
  }

  @Suppress("UsagesOfObsoleteApi")
  @Deprecated("Overriding needsReadActionToPrepareTask() in ReformatCodeProcessor is deprecated", ReplaceWith(""))
  @ApiStatus.ScheduledForRemoval
  override fun needsReadActionToPrepareTask(): Boolean {
    return false
  }

  final override fun isRunTaskInWriteAction(file: VirtualFile): Boolean = true

  /**
   * Returns the task that formats [psiFile].
   *
   * It is kept for legacy reasons
   *
   * The processor calls it only for an instance of a subclass,
   * or when the registry key `reformat.code.processor.wait.for.async.doc.commit` is `false`.
   */
  @Deprecated("Overriding prepareTask() in ReformatCodeProcessor is deprecated")
  @ApiStatus.ScheduledForRemoval
  @Throws(IncorrectOperationException::class)
  override fun prepareTask(psiFile: PsiFile, processChangedTextOnly: Boolean): FutureTask<Boolean> {
    @Suppress("DEPRECATION")
    return super.prepareTask(psiFile, processChangedTextOnly)
  }

  @ApiStatus.Internal
  override suspend fun processFile(
    project: Project,
    file: VirtualFile,
    isProcessChangedTextOnly: Boolean,
    isAlternativeResolveAllowed: Boolean,
    commandRunner: LayoutCodeProcessor.LayoutCodeCommandRunner,
  ): Boolean {
    if (isPrepareTaskPossiblyOverridden || !isWaitForBackgroundCommit()) {
      // calls the legacy prepareTask()
      val success = super.processFile(project, file, isProcessChangedTextOnly, isAlternativeResolveAllowed, commandRunner)
      readAction { afterTaskCompleted() }
      return success
    }

    val psiFile = readAction { file.takeIf { it.isValid }?.findPsiFile(project) } ?: return true // keep processing other files
    val doNotKeepLineBreaks = confirmSecondReformat(psiFile)
    val fileSettings = awaitFileCodeStyleSettings(psiFile)
    val success = withStructuredAsyncDocumentFormatting {
      constrainedReadAndWriteAction(ReadConstraint.withDocumentsCommitted(project)) {
        val psiFile = file.takeIf { it.isValid }?.findPsiFile(project) ?: return@constrainedReadAndWriteAction value(true)
        val rangesToFormat = when {
          isProcessChangedTextOnly -> getChangedRangesToFormat(psiFile)
          else -> getRangesToFormat(psiFile)
        }

        withAlternativeResolveIfAllowed(isAlternativeResolveAllowed) {
          CodeFormattingData.prepare(psiFile, rangesToFormat)
        }

        writeAction {
          runPreparedWriteTaskInsideCommand(project, file, commandRunner, true) {
            LOG.debug { "reformat ${psiFile.name} uses $fileSettings" }
            CodeStyle.computeWithLocalSettings(myProject, fileSettings) { localSettings ->
              if (doNotKeepLineBreaks) {
                localSettings.getCommonSettings(psiFile.language).KEEP_LINE_BREAKS = false
              }
              doReformat(psiFile, rangesToFormat, isProcessChangedTextOnly)
            }
          }
        }
      }
    }
    readAction { afterTaskCompleted() }
    return success
  }

  @ApiStatus.Internal
  override fun processFileInEdtWa(
    project: Project,
    file: VirtualFile,
    isProcessChangedTextOnly: Boolean,
    commandRunner: LayoutCodeProcessor.LayoutCodeCommandRunner,
  ): Boolean {
    if (isPrepareTaskPossiblyOverridden) {
      // calls the legacy prepareTask()
      val success = super.processFileInEdtWa(project, file, isProcessChangedTextOnly, commandRunner)
      afterTaskCompleted()
      return success
    }

    val psiFile = file.takeIf { it.isValid }?.findPsiFile(project) ?: return true // keep processing other files

    PsiDocumentManager.getInstance(myProject).let { manager ->
      val document = manager.getDocument(psiFile)
      if (document != null) {
        manager.commitDocument(document)
      }
    }

    val rangesToFormat = when {
      isProcessChangedTextOnly -> getChangedRangesToFormat(psiFile)
      else -> getRangesToFormat(psiFile)
    }

    CodeFormattingData.prepare(psiFile, rangesToFormat)

    val fileSettings = CodeStyle.getSettings(psiFile)
    LOG.debug { "reformat ${psiFile.name} uses $fileSettings" }
    val success = runPreparedWriteTaskInsideCommand(project, file, commandRunner, true) {
      doReformat(psiFile, rangesToFormat, isProcessChangedTextOnly)
    }
    afterTaskCompleted()
    return success
  }

  @Throws(IncorrectOperationException::class)
  final override fun prepareWriteTask(psiFile: PsiFile, processChangedTextOnly: Boolean): Callable<Boolean> {
    val [fileToProcess, commitAction] = runReadActionBlocking {
      val psiFileValid = psiFile.ensureValid()
      if (psiFileValid != null) {
        val instance = PsiDocumentManager.getInstance(myProject)
        val document = instance.getDocument(psiFileValid)
        if (document != null) {
          return@runReadActionBlocking Pair(
            psiFileValid,
            Runnable { instance.commitDocument(document) }
          )
        }
      }
      Pair(psiFileValid, null)
    }

    if (fileToProcess == null) {
      return Callable { false }
    }

    val changedRangesToFormate = when {
      processChangedTextOnly -> runReadActionBlocking { getChangedRangesToFormat(psiFile) }
      else -> null
    }

    val prepareRangesForFormat = Computable {
      val formattingRanges = changedRangesToFormate ?: getRangesToFormat(psiFile)
      CodeFormattingData.prepare(fileToProcess, formattingRanges)
      formattingRanges
    }

    val rangesForFormat = Ref.create<List<TextRange>>()
    if (commitAction == null) {
      rangesForFormat.set(runReadActionBlocking { prepareRangesForFormat.compute() })
    }

    val doNotKeepLineBreaks = confirmSecondReformatBlocking(psiFile)

    val fileSettings = awaitFileCodeStyleSettingsBlocking(fileToProcess)
    return Callable {
      if (LOG.isDebugEnabled()) {
        LOG.debug("reformat " + fileToProcess.getName() + " uses " + fileSettings)
      }
      CodeStyle.computeWithLocalSettings(myProject, fileSettings) { localSettings ->
        if (doNotKeepLineBreaks) {
          localSettings.getCommonSettings(fileToProcess.getLanguage()).KEEP_LINE_BREAKS = false
        }
        if (commitAction != null) {
          commitAction.run()
          rangesForFormat.set(prepareRangesForFormat.compute())
        }
        doReformat(psiFile, rangesForFormat.get()!!, processChangedTextOnly)
      }
    }
  }

  @RequiresReadLock
  private fun afterTaskCompleted() {
    val [document, textBeforeFormatting] = docAndTextBeforeFormatting ?: return
    infoCollector?.prepareUserNotificationMessage(document, textBeforeFormatting)
    docAndTextBeforeFormatting = null
  }

  private suspend fun confirmSecondReformat(file: PsiFile): Boolean {
    val doNotKeepLineBreaks: Boolean = readAction {
      isDoNotKeepLineBreaks(file)
    }
    if (!doNotKeepLineBreaks || isSecondReformatDisabled()) return false

    if (!CodeInsightSettings.getInstance().ENABLE_SECOND_REFORMAT) {
      return withContext(Dispatchers.EDT) { askSecondReformat() }
    }
    return true
  }

  private fun confirmSecondReformatBlocking(file: PsiFile): Boolean {
    val doNotKeepLineBreaks: Boolean = runReadActionBlocking {
      isDoNotKeepLineBreaks(file)
    }
    if (!doNotKeepLineBreaks || isSecondReformatDisabled()) return false

    if (!CodeInsightSettings.getInstance().ENABLE_SECOND_REFORMAT) {
      return invokeAndWaitIfNeeded { askSecondReformat() }
    }
    return true
  }

  @RequiresEdt
  private fun askSecondReformat(): Boolean {
    val settings = CodeInsightSettings.getInstance()
    return MessageDialogBuilder.yesNo(
      title = CodeInsightBundle.message("second.reformat"),
      message = CodeInsightBundle.message("do.you.want.to.remove.custom.line.breaks")
    )
      .doNotAsk(object : DoNotAskOption.Adapter() {
        override fun rememberChoice(isSelected: Boolean, exitCode: Int) {
          if (isSelected) {
            settings.ENABLE_SECOND_REFORMAT = exitCode == DialogWrapper.OK_EXIT_CODE
            PropertiesComponent.getInstance().setValue(SECOND_REFORMAT_CONFIRMED, true)
          }
        }
      }).ask(myProject)
  }

  private fun doReformat(file: PsiFile, ranges: List<TextRange>, processChangedTextOnly: Boolean): Boolean {
    val fileToProcess = file.ensureValid()
    if (fileToProcess == null) {
      LOG.warn("Invalid file " + file.getName() + ", skipping reformat")
      return false
    }
    CodeFormatterFacade.FORMATTING_CANCELLED_FLAG.set(false)
    try {
      val document = PsiDocumentManager.getInstance(myProject).getDocument(fileToProcess)
      val infoCollector = infoCollector
      if (infoCollector != null && document == null) {
        LOG.error("document is null")
      }

      val before = document?.getImmutableCharSequence()
      if (!isSecondReformatDisabled()) {
        KeptLineFeedsCollector.setup(fileToProcess)
      }
      try {
        LOG.debug { "explicit reformat for ${file.getName()}" }
        CodeStyleManager.getInstance(myProject).reformatText(fileToProcess, ranges, processChangedTextOnly)
      }
      catch (pce: ProcessCanceledException) {
        if (before != null) {
          document.setText(before)
        }
        infoCollector?.reformatCodeNotification = CodeInsightBundle.message("hint.text.formatting.canceled")
        return false
      }
      finally {
        val segments = KeptLineFeedsCollector.getLineFeedsAndCleanup()
        if (!segments.isEmpty() && infoCollector != null) {
          infoCollector.secondFormatNotification = CodeInsightBundle.message("hint.text.custom.line.breaks.are.preserved")
          setDoNotKeepLineBreaks(fileToProcess)
        }
        else {
          fileToProcess.putUserData(SECOND_FORMAT_KEY, null)
        }
      }

      if (infoCollector != null && document != null && before != null) {
        docAndTextBeforeFormatting = document to before
      }

      return !CodeFormatterFacade.FORMATTING_CANCELLED_FLAG.get()
    }
    catch (e: IncorrectOperationException) {
      LOG.error(e)
      return false
    }
    finally {
      this.ranges.clear()
    }
  }

  private fun isDoNotKeepLineBreaks(file: PsiFile?): Boolean {
    val previous = SECOND_FORMAT_KEY.get(file)
    return previous != null && previous.first == file!!.getModificationStamp() &&
           (Date().time - previous.second.time < 5000) &&
           ranges == previous.third
  }

  @RequiresReadLock
  private fun LayoutCodeInfoCollector.prepareUserNotificationMessage(document: Document, before: CharSequence) {
    val number = VcsFacade.getInstance().calculateChangedLinesNumber(document, before)
    if (number > 0) {
      val message = CodeInsightBundle.message("hint.text.formatted.line", number)
      reformatCodeNotification = message
    }
  }

  @RequiresReadLock
  private fun getRangesToFormat(psiFile: PsiFile): List<TextRange> = when {
    selectionModel != null -> getSelectedRanges(selectionModel)
    ranges.isNotEmpty() -> ranges
    else -> listOf(psiFile.textRange)
  }

  companion object {
    private val LOG: Logger = CodeStyle.LOG
    private val SECOND_FORMAT_KEY = Key.create<Triple<Long, Date, List<TextRange>>>("second.format")
    private const val SECOND_REFORMAT_CONFIRMED = "second.reformat.confirmed.2"

    @RequiresReadLock
    private fun getChangedRangesToFormat(psiFile: PsiFile): List<TextRange> =
      VcsFacade.getInstance().getChangedRangesInfo(psiFile)?.allChangedRanges ?: listOf()

    private fun isSecondReformatDisabled(): Boolean =
      !CodeInsightSettings.getInstance().ENABLE_SECOND_REFORMAT &&
      PropertiesComponent.getInstance().isValueSet(SECOND_REFORMAT_CONFIRMED)

    private fun PsiFile.ensureValid(): PsiFile? {
      if (isValid()) return this

      val virtualFile = getVirtualFile()
      if (!virtualFile.isValid()) return null

      val provider = getManager().findViewProvider(virtualFile)
      if (provider == null) return null

      val language = getLanguage()
      return if (provider.hasLanguage(language)) provider.getPsi(language) else provider.getPsi(provider.getBaseLanguage())
    }

    private fun isWaitForBackgroundCommit() =
      RegistryManager.getInstance().get("reformat.code.processor.wait.for.async.doc.commit").asBoolean()

    private fun getProgressText(): @NlsContexts.ProgressText String = CodeStyleBundle.message("reformat.progress.common.text")

    @JvmStatic
    fun getCommandName(): @NlsContexts.Command String = CodeStyleBundle.message("process.reformat.code")
  }
}
