// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.impl.features.highlighting

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.codeInsight.daemon.impl.AnnotationHolderImpl
import com.intellij.codeInsight.daemon.impl.AnnotationSessionImpl
import com.intellij.codeInsight.daemon.impl.BackgroundUpdateHighlightersUtil
import com.intellij.codeInsight.daemon.impl.DaemonCodeAnalyzerEx
import com.intellij.codeInsight.daemon.impl.DaemonCodeAnalyzerImpl
import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInsight.daemon.impl.HighlightInfoType
import com.intellij.codeInsight.highlighting.HyperlinkAnnotator
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.injected.editor.VirtualFileWindow
import com.intellij.lang.annotation.Annotation
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.colors.CodeInsightColors
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.ProperTextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.customization.LspDiagnosticsSupport
import com.intellij.platform.lsp.api.customization.LspDocumentLinkDisabled
import com.intellij.platform.lsp.api.customization.LspSemanticTokensSupport
import com.intellij.platform.lsp.impl.LspClientImpl
import com.intellij.platform.lsp.impl.LspClientManagerImpl
import com.intellij.platform.lsp.impl.LspCoroutineScopeService
import com.intellij.platform.lsp.util.getRangeInDocument
import com.intellij.problems.WolfTheProblemSolver
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.util.ThreeState
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.intellij.util.containers.ContainerUtil
import com.intellij.util.containers.Java11Shim
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.annotations.TestOnly
import org.jetbrains.annotations.VisibleForTesting
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Applies LSP highlighting reactively without restarting the daemon.
 *
 * When caches are updated (diagnostics received, semantic tokens refreshed, etc.),
 * [scheduleHighlightingRefresh] launches a coroutine on a **serialized dispatcher** that converts cache data
 * to [HighlightInfo] and applies it via [BackgroundUpdateHighlightersUtil.setHighlightersToEditor] in a background read action.
 * No [com.intellij.codeInsight.daemon.DaemonCodeAnalyzer.restart] is involved, so other inspections
 * continue undisturbed.
 *
 * A per-file cache generation counter deduplicates rapid updates: if a later [scheduleHighlightingRefresh] has already
 * incremented the cache generation, an earlier coroutine skips the expensive apply.
 * "Cache generation" = a monotonic counter incremented each time any LSP cache (diagnostics, semantic tokens, etc.)
 * is updated for a given file.
 */
@Service(Service.Level.PROJECT)
internal class LspHighlightingApplier(private val project: Project) {

  // Weak keys: the daemon pass reports for every editor, including the in-memory files of diff viewers and dialogs,
  // which never get a file-closed event. Entries are not dropped on close either: a refresh still in flight would
  // then report a generation above the restarted counter, and the Wolf gate would drop the newer reports.
  private val fileToCurrentGeneration: ConcurrentMap<VirtualFile, AtomicLong> = Java11Shim.INSTANCE.createConcurrentWeakMap()
  private val filesWithWolfReportedErrors = ContainerUtil.createWeakSet<VirtualFile>()
  private val fileToLastWolfWrittenGen = WeakHashMap<VirtualFile, Long>()

  private val serializedDispatcher = Dispatchers.Default.limitedParallelism(1)

  private val highlightersLock = ReentrantLock()

  /** The generation of the highlighters in the editor, see [writeHighlighters]. Guarded by [highlightersLock]. */
  private val fileToLastWrittenGen = WeakHashMap<VirtualFile, Long>()

  /**
   * Called when any LSP cache is updated for the given [file].
   * Increments the cache generation counter and launches a coroutine to apply highlights.
   *
   * If multiple refreshes queue up before any of them starts running, only the latest coroutine actually applies.
   */
  fun scheduleHighlightingRefresh(file: VirtualFile) {
    val generationCounter = fileToCurrentGeneration.computeIfAbsent(file) { AtomicLong() }
    val gen = generationCounter.incrementAndGet()
    launchRefresh(file, generationCounter, gen)
  }

  /**
   * Like [scheduleHighlightingRefresh], but waits [EDIT_DEBOUNCE] first, so a typing burst coalesces into
   * one refresh. The generation is claimed synchronously: this call supersedes every earlier refresh, and
   * any refresh scheduled later supersedes this one. The window is invisible on screen: the applied
   * highlighters are range markers and follow the edits meanwhile.
   */
  fun scheduleHighlightingRefreshDebounced(file: VirtualFile) {
    val generationCounter = fileToCurrentGeneration.computeIfAbsent(file) { AtomicLong() }
    val gen = generationCounter.incrementAndGet()
    LspCoroutineScopeService.getInstance(project).cs.launch {
      // The override is null in production; only tests set it.
      @Suppress("TestOnlyProblems")
      delay(editDebounceOverride ?: EDIT_DEBOUNCE)
      if (generationCounter.get() > gen) return@launch
      launchRefresh(file, generationCounter, gen)
    }
  }

  private fun launchRefresh(file: VirtualFile, generationCounter: AtomicLong, gen: Long) {
    LspCoroutineScopeService.getInstance(project).cs.launch(serializedDispatcher) {
      if (generationCounter.get() > gen) return@launch
      if (FileDocumentManager.getInstance().getCachedDocument(file) == null) {
        // No editor shows the file, and its highlighters went away with its document. A server can push diagnostics
        // for files that it does not have open, and loading their documents would read each of them for nothing.
        // A file that had errors when it was open loses its problem mark, as after an apply of no highlights.
        reportErrorsToWolf(file, emptyList(), gen)
        return@launch
      }
      val highlights = readAction { collectHighlightsForApply(file) } ?: return@launch
      afterCollectHook?.invoke(file)
      val applied = readAction {
        // An edit after the collect makes the ranges stale, and the edit itself scheduled a replacement refresh.
        if (highlights.document.modificationStamp != highlights.collectedModStamp) return@readAction false
        // A live template, such as an inline rename, holds the daemon, and the server analyzes the half-typed text.
        // When the daemon resumes, LspHighlightingPass applies the cache.
        if ((DaemonCodeAnalyzer.getInstance(project) as? DaemonCodeAnalyzerImpl)?.isUpdateByTimerSuspended == true) return@readAction false
        applyHighlightsToEditor(highlights, file, gen)
      }
      if (!applied) return@launch
      reportErrorsToWolf(file, highlights.highlights, gen)
    }
  }

  /** Invoked after the collect read action and before the apply read action. Lets a test interleave an edit deterministically. */
  @set:TestOnly
  @Volatile
  internal var afterCollectHook: (suspend (VirtualFile) -> Unit)? = null

  private fun collectHighlightsForApply(file: VirtualFile): HighlightsToApply? {
    if (file is VirtualFileWindow) return null
    // The refresh is scheduled asynchronously, so the file may have been deleted/invalidated between the cache update and this read action
    if (!file.isValid) return null
    val psiFile = PsiManager.getInstance(project).findFile(file) ?: return null
    val document = FileDocumentManager.getInstance().getCachedDocument(file) ?: return null
    val groupId = GROUP_ID
    if (groupId == UNREGISTERED_PASS_ID) return null
    val highlights = collectHighlightInfos(psiFile, file, document)
    return HighlightsToApply(document, highlights, groupId, document.modificationStamp)
  }

  /**
   * Applies highlights to the whole document in an additional highlighting session, outside a daemon pass.
   *
   * @return false when the editor already has the highlighters of [gen] or of a newer generation
   */
  @RequiresReadLock
  @RequiresBackgroundThread
  private fun applyHighlightsToEditor(data: HighlightsToApply, file: VirtualFile, gen: Long): Boolean {
    val psiFile = PsiDocumentManager.getInstance(project).getPsiFile(data.document) ?: return true
    val document = data.document
    return withHighlightersLock {
      // The refresh suspends between its collect and this write, so a refresh of a later server answer can overtake it.
      // Each refresh has its own generation, so only LspHighlightingPass can have written the same one. The pass always has
      // the committed PSI, and this refresh can have skipped the diagnostics outside an uncommitted PSI.
      if (gen <= (fileToLastWrittenGen[file] ?: -1L)) return@withHighlightersLock false
      // The session is the one that setHighlightersToEditor finds through the current progress indicator.
      DaemonCodeAnalyzerEx.getInstanceEx(project).runInsideAdditionalHighlightingSession(
        psiFile, null, ProperTextRange(0, document.textLength), false,
      ) { _ ->
        BackgroundUpdateHighlightersUtil.setHighlightersToEditor(project, psiFile, document, 0, document.textLength, data.highlights, data.groupId)
      }
      fileToLastWrittenGen[file] = gen
      true
    }
  }

  /**
   * Runs [action], which writes LSP highlighters, while no other write of LSP highlighters in the project runs.
   *
   * [LspHighlightingPass] and this service write the highlighters of the same group from different background threads.
   * Each write first reads the old highlighters and then adds the new ones. Two writes at the same time both read
   * the same old highlighters, and then both add a highlighter for the same diagnostic.
   * The wait checks for cancellation, so a pending write action does not wait behind it.
   */
  @RequiresBackgroundThread
  @VisibleForTesting
  internal fun <T> withHighlightersLock(action: () -> T): T {
    while (!highlightersLock.tryLock(LOCK_POLL_MS, TimeUnit.MILLISECONDS)) {
      ProgressManager.checkCanceled()
    }
    try {
      return action()
    }
    finally {
      highlightersLock.unlock()
    }
  }

  /**
   * Collects the highlights of [file] from the caches and gives them to [write], as one write of [withHighlightersLock].
   *
   * The read of the caches is inside the lock. Otherwise a server answer that comes after the read lets the refresh write
   * first, and [write] removes the highlighters of that answer. No later pass brings them back while the PSI stays the same.
   *
   * @return the generation of the highlights, for [reportErrorsToWolf]
   */
  @RequiresReadLock
  @RequiresBackgroundThread
  fun writeHighlighters(psiFile: PsiFile, file: VirtualFile, document: Document, write: (List<HighlightInfo>) -> Unit): Long {
    return withHighlightersLock {
      // Snapshot the generation *before* reading the caches: the highlights are then never older than it.
      val gen = currentGeneration(file)
      write(collectHighlightInfos(psiFile, file, document))
      fileToLastWrittenGen[file] = gen
      gen
    }
  }

  private class HighlightsToApply(
    val document: Document,
    val highlights: List<HighlightInfo>,
    val groupId: Int,
    val collectedModStamp: Long,
  )

  fun collectHighlightInfos(psiFile: PsiFile, file: VirtualFile, document: Document): List<HighlightInfo> {
    val clients = LspClientManagerImpl.getInstanceImpl(project).getClientsWithThisFileOpen(file)
    if (clients.isEmpty()) return emptyList()

    val result = mutableListOf<HighlightInfo>()
    for (client in clients) {
      collectDiagnosticHighlightInfos(client, psiFile, file, document, result)
      collectSemanticTokenHighlightInfos(client, file, result)
      collectDocumentLinkHighlightInfos(client, file, result)
    }
    return result
  }

  private fun collectDiagnosticHighlightInfos(
    client: LspClientImpl,
    psiFile: PsiFile,
    file: VirtualFile,
    document: Document,
    result: MutableList<HighlightInfo>,
  ) {
    val diagnosticsSupport = client.descriptor.lspCustomization.diagnosticsCustomizer as? LspDiagnosticsSupport ?: return
    val diagnosticsAndQuickFixes = client.getDiagnosticsAndQuickFixes(file)
    if (diagnosticsAndQuickFixes.isEmpty()) return

    val session = AnnotationSessionImpl.create(psiFile)

    // Uses deprecated AnnotationHolderImpl because no non-deprecated alternative exists
    // for converting LSP diagnostics to HighlightInfo outside an Annotator.
    @Suppress("DEPRECATION")
    val holder = AnnotationHolderImpl(session, false)
    holder.runAnnotatorWithContext(psiFile)

    for (item in diagnosticsAndQuickFixes) {
      val textRange = getRangeInDocument(document, item.diagnostic.range) ?: continue
      // The document can be ahead of the PSI: a publishDiagnostics notification may arrive after the user typed
      // but before the daemon reparses (commits) the file. AnnotationBuilder.range validates against the committed
      // PsiFile, so a range in the not-yet-reparsed tail would throw (IJPL-236846). Skip it this run; the reparse
      // triggers LspHighlightingPass, which re-runs this with the committed PSI and applies it properly.
      if (!psiFile.textRange.contains(textRange)) continue
      holder.clear()
      diagnosticsSupport.createAnnotation(holder, item.diagnostic, textRange, item.quickFixes)
      for (annotation in holder) {
        result.add(convertAnnotationToHighlightInfo(annotation))
      }
    }
  }

  private fun collectSemanticTokenHighlightInfos(
    client: LspClientImpl,
    file: VirtualFile,
    result: MutableList<HighlightInfo>,
  ) {
    val semanticTokensSupport = client.descriptor.lspCustomization.semanticTokensCustomizer
                                  as? LspSemanticTokensSupport ?: return
    val tokens = client.highlightingCacheRegistry.semanticTokensCache.getHighlightings(file)
    for (token in tokens) {
      val textAttributesKey = semanticTokensSupport.getTextAttributesKey(
        token.highlightingInfo.tokenType, token.highlightingInfo.tokenModifiers
      ) ?: continue
      val info = HighlightInfo.newHighlightInfo(HighlightInfoType.INFORMATION)
        .range(token.textRange)
        .textAttributes(textAttributesKey)
        .severity(HighlightSeverity.TEXT_ATTRIBUTES)
        .createUnconditionally()
      result.add(info)
    }
  }

  private fun collectDocumentLinkHighlightInfos(
    client: LspClientImpl,
    file: VirtualFile,
    result: MutableList<HighlightInfo>,
  ) {
    val customizer = client.descriptor.lspCustomization.documentLinkCustomizer
    if (customizer is LspDocumentLinkDisabled) return
    val documentLinks = client.highlightingCacheRegistry.documentLinkCache.getHighlightings(file)
    for (link in documentLinks) {
      val info = HighlightInfo.newHighlightInfo(HighlightInfoType.INFORMATION)
        .range(link.textRange)
        .textAttributes(CodeInsightColors.INACTIVE_HYPERLINK_ATTRIBUTES)
        .severity(HighlightSeverity.TEXT_ATTRIBUTES)

      val tooltip = link.highlightingInfo.tooltip
      if (tooltip != null) {
        val shortcutsText = HyperlinkAnnotator.getGoToDeclarationShortcutsText()
        info.descriptionAndTooltip(if (shortcutsText.isNotEmpty()) "$tooltip ($shortcutsText)" else tooltip)
      }
      result.add(info.createUnconditionally())
    }
  }

  /**
   * Snapshot of the current cache generation for [file]. Pass this back to [reportErrorsToWolf] together with
   * highlights collected from the cache so that a stale snapshot can't overwrite a newer Wolf write.
   */
  fun currentGeneration(file: VirtualFile): Long {
    return fileToCurrentGeneration[file]?.get() ?: 0L
  }

  /**
   * @param observedGen the cache generation at the time [highlights] was collected. Reports with a strictly older
   *   generation than the last committed one are dropped to prevent stale snapshots from racing newer ones.
   */
  fun reportErrorsToWolf(file: VirtualFile, highlights: List<HighlightInfo>, observedGen: Long) {
    val hasErrors = highlights.any { it.severity == HighlightSeverity.ERROR }

    val addClearNoAction: ThreeState = synchronized(filesWithWolfReportedErrors) {
      val last = fileToLastWolfWrittenGen[file] ?: -1L
      if (observedGen < last) return@synchronized ThreeState.UNSURE

      fileToLastWolfWrittenGen[file] = observedGen
      if (hasErrors) {
        filesWithWolfReportedErrors.add(file)
        ThreeState.YES
      }
      else if (filesWithWolfReportedErrors.remove(file)) {
        ThreeState.NO
      }
      else {
        ThreeState.UNSURE
      }
    }

    // WolfTheProblemSolver may need read action to handle problems, do not call from synchronized block
    when (addClearNoAction) {
      ThreeState.YES -> WolfTheProblemSolver.getInstance(project).reportProblemsFromExternalSource(file, LSP_EXTERNAL_SOURCE)
      ThreeState.NO -> WolfTheProblemSolver.getInstance(project).clearProblemsFromExternalSource(file, LSP_EXTERNAL_SOURCE)
      ThreeState.UNSURE -> Unit /* do nothing */
    }
  }

  companion object {
    private const val LSP_EXTERNAL_SOURCE: String = "LSP"
    private const val LOCK_POLL_MS: Long = 10
    const val UNREGISTERED_PASS_ID: Int = -1

    /** How long [scheduleHighlightingRefreshDebounced] waits, so one refresh serves a whole typing burst. */
    val EDIT_DEBOUNCE: Duration = 40.milliseconds

    /**
     * Widens or disables the debounce window in tests, where the production value is too
     * timing-sensitive to assert against.
     */
    @set:TestOnly
    @Volatile
    var editDebounceOverride: Duration? = null

    /**
     * Assigned by the platform via [com.intellij.codeHighlighting.TextEditorHighlightingPassRegistrar.registerTextEditorHighlightingPass].
     * Volatile because it's written from the registration thread and read from highlighting coroutines.
     */
    @Volatile
    var GROUP_ID: Int = UNREGISTERED_PASS_ID

    fun getInstance(project: Project): LspHighlightingApplier = project.service()

    fun convertAnnotationToHighlightInfo(annotation: Annotation): HighlightInfo {
      val type = toHighlightInfoType(annotation.highlightType, annotation.severity)
      val builder = HighlightInfo.newHighlightInfo(type)
        .range(annotation.startOffset, annotation.endOffset)
        .severity(annotation.severity)

      annotation.message?.let { builder.description(it) }
      annotation.tooltip?.let { builder.escapedToolTip(it) }
      annotation.enforcedTextAttributes
        ?.let { builder.textAttributes(it) } ?: builder.textAttributes(annotation.textAttributes)
      if (annotation.isAfterEndOfLine) builder.endOfLine()
      if (annotation.isFileLevelAnnotation) builder.fileLevelAnnotation()
      annotation.gutterIconRenderer?.let { builder.gutterIconRenderer(it) }

      for (fix in annotation.quickFixes.orEmpty()) {
        builder.registerFix(fix.quickFix, null, null, fix.textRange, fix.key)
      }

      return builder.createUnconditionally()
    }

    private fun toHighlightInfoType(problemHighlightType: ProblemHighlightType, severity: HighlightSeverity): HighlightInfoType {
      if (problemHighlightType == ProblemHighlightType.LIKE_UNUSED_SYMBOL) return HighlightInfoType.UNUSED_SYMBOL
      if (problemHighlightType == ProblemHighlightType.LIKE_UNKNOWN_SYMBOL) return HighlightInfoType.WRONG_REF
      if (problemHighlightType == ProblemHighlightType.LIKE_DEPRECATED) return HighlightInfoType.DEPRECATED
      if (problemHighlightType == ProblemHighlightType.LIKE_MARKED_FOR_REMOVAL) return HighlightInfoType.MARKED_FOR_REMOVAL
      if (problemHighlightType == ProblemHighlightType.POSSIBLE_PROBLEM) return HighlightInfoType.POSSIBLE_PROBLEM
      return HighlightInfo.convertSeverity(severity)
    }
  }
}
