// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.markdown.frontend.editor.livepreview

import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.ex.AnActionListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.editor.Caret
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.FoldRegion
import com.intellij.openapi.editor.actionSystem.EditorAction
import com.intellij.openapi.editor.actionSystem.EditorActionHandler
import com.intellij.openapi.editor.actions.InactiveEditorAction
import com.intellij.openapi.editor.colors.EditorColorsListener
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.event.BulkAwareDocumentListener
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseEventArea
import com.intellij.openapi.editor.event.EditorMouseListener
import com.intellij.openapi.editor.event.SelectionEvent
import com.intellij.openapi.editor.event.SelectionListener
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.ex.FoldingListener
import com.intellij.openapi.editor.ex.SoftWrapChangeListener
import com.intellij.openapi.editor.ex.util.EditorScrollingPositionKeeper
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.TextRange
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.text.CharArrayUtil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.intellij.plugins.markdown.editor.livepreview.MarkdownLivePreviewSpec
import org.intellij.plugins.markdown.editor.livepreview.MarkdownLivePreviewSpecSet
import org.intellij.plugins.markdown.editor.livepreview.isLivePreviewEnabled
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import javax.swing.SwingUtilities

/**
 * Applies element presentations to one editor while preserving its carets, selections, and viewport.
 * Revealing source removes its owned folds and their decorations.
 */
@ApiStatus.Internal
class MarkdownLivePreviewReconciler private constructor(
  private val project: Project,
  private val editor: EditorEx,
) : Disposable {

  private var presentation: MarkdownLivePreviewPresentation? = null

  /**
   * The regions we own, keyed by the range each conceals. Regions move with the text, so [reconcileNow]
   * re-keys them from the regions themselves before it trusts the keys.
   */
  private val ownedRegions = LinkedHashMap<TextRange, OwnedFold>()
  private val presentationFactory = MarkdownLivePreviewPresentationFactory(project, editor)

  /** The elements already revealed, so [revealNow] can act on the difference alone. */
  private var revealedElements = emptySet<MarkdownLivePreviewElementPresentation>()

  /** Completes when [reconcileNow] first brings a presentation to the editor. */
  private val presented = CompletableDeferred<Unit>()

  /** Becomes true when a caret position or a selection first changes after [presented] completes, or before the first editor action. */
  private var caretMoved = false

  /** Keep the layout stable from the initial press until the editor has the final selection. */
  internal var isMouseSelecting = false
    private set

  /** True while we disable the caret painting, because a caret rests on an owned fold before [caretMoved]. */
  private var caretDisabled = false

  /** Set while we are mutating folds ourselves, so our own listeners do not reenter. */
  private var updating = false
  private var reconcileScheduled = false
  @Volatile private var disposed = false

  init {
    Disposer.register(this, presentationFactory)
    editor.caretModel.addCaretListener(object : CaretListener {
      override fun caretPositionChanged(event: CaretEvent) = onCaretChanged(event.oldPosition != event.newPosition)
      override fun caretAdded(event: CaretEvent) = onCaretChanged(true)
      override fun caretRemoved(event: CaretEvent) = onCaretChanged(true)
    }, this)
    editor.selectionModel.addSelectionListener(object : SelectionListener {
      override fun selectionChanged(event: SelectionEvent) = onCaretChanged(!event.oldRanges.contentEquals(event.newRanges))
    }, this)
    editor.addEditorMouseListener(object : EditorMouseListener {
      override fun mousePressed(event: EditorMouseEvent) {
        if (!SwingUtilities.isLeftMouseButton(event.mouseEvent)) return
        isMouseSelecting = !event.isConsumed && (event.area == EditorMouseEventArea.EDITING_AREA ||
                                                 event.area == EditorMouseEventArea.LINE_NUMBERS_AREA)
      }

      override fun mouseReleased(event: EditorMouseEvent) {
        if (!isMouseSelecting) {
          if (!caretMoved && !event.isConsumed && event.area == EditorMouseEventArea.EDITING_AREA) markCaretMoved()
          return
        }
        if (!SwingUtilities.isLeftMouseButton(event.mouseEvent)) return
        if (event.mouseEvent.clickCount != 2) selectHiddenHeadingMarkers() // a double click selects a word
        isMouseSelecting = false
        if (event.area == EditorMouseEventArea.EDITING_AREA) {
          caretMoved = true
          if (event.mouseEvent.clickCount == 1 && !editor.selectionModel.hasSelection()) presentationFactory.moveCaretToClick(event)
        }
        onCaretChanged(false)
      }
    }, this)
    editor.document.addDocumentListener(object : BulkAwareDocumentListener {
      override fun documentChangedNonBulk(event: DocumentEvent) = scheduleReconcile()
      override fun bulkUpdateFinished(document: Document) = scheduleReconcile()
    }, this)
    editor.foldingModel.addListener(object : FoldingListener {
      override fun onFoldProcessingEnd() = scheduleReconcile()
    }, this)
    editor.addPropertyChangeListener({ scheduleReconcile() }, this)
    ApplicationManager.getApplication().messageBus.connect(this).subscribe(EditorColorsManager.TOPIC, EditorColorsListener {
      scheduleReconcile()
    })
    ApplicationManager.getApplication().messageBus.connect(this).subscribe(AnActionListener.TOPIC, object : AnActionListener {
      override fun beforeActionPerformed(action: AnAction, event: AnActionEvent) {
        if (caretMoved || action !is EditorAction || action is InactiveEditorAction || event.getData(CommonDataKeys.EDITOR) !== editor) return
        if (event.actionManager.getId(action) == IdeActions.ACTION_EDITOR_ESCAPE) return
        markCaretMoved()
      }
    })
    editor.softWrapModel.addSoftWrapChangeListener(object : SoftWrapChangeListener {
      override fun softWrapsChanged() = scheduleReconcile()
      override fun recalculationEnds() = scheduleReconcile()
    })
  }

  /** Hands over the specs computed for one state of the document and brings the editor in line with them. */
  suspend fun publishSpecs(specSet: MarkdownLivePreviewSpecSet?) {
    withContext(Dispatchers.EDT) {
      val presentation = if (specSet == null) null else prepareSpecs(specSet) ?: return@withContext
      applySpecs(presentation)
    }
  }

  private fun prepareSpecs(specSet: MarkdownLivePreviewSpecSet): MarkdownLivePreviewPresentation? {
    ThreadingAssertions.assertEventDispatchThread()
    if (editor.isDisposed || disposed) return null
    if (!specSet.documentVersion.matches(editor.document, project)) return null
    if (presentation?.documentVersion?.matchesDocument(specSet.documentVersion) != true) {
      presentationFactory.documentChanged()
    }
    return presentationFactory.create(specSet)
  }

  private fun applySpecs(presentation: MarkdownLivePreviewPresentation?) {
    ThreadingAssertions.assertEventDispatchThread()
    if (editor.isDisposed || disposed) return
    if (presentation?.documentVersion?.matches(editor.document, project) == false) return
    this@MarkdownLivePreviewReconciler.presentation = presentation
    revealedElements = emptySet()
    reconcileNow()
  }

  @TestOnly
  @RequiresEdt
  fun hasCurrentSpecs(): Boolean = currentPresentation() != null

  /**
   * Brings the fold regions fully in line with the current specs and caret positions, adding and removing
   * only what actually differs. Does nothing while the specs describe an older state of the document; the
   * next highlighting pass supersedes them.
   */
  @RequiresEdt
  fun reconcileNow() {
    if (updating || editor.isDisposed || disposed || editor.document.isInBulkUpdate) return
    if (!editor.isLivePreviewEnabled() || presentation == null) {
      removeAllOwned()
      return
    }
    if (isMouseSelecting) return
    val presentation = currentPresentation() ?: return
    val revealed = findRevealedElements(presentation)
    runEditorUpdate {
      reconcileFoldRegions(desiredRegions(presentation, revealed), presentationFactory.prepareFolds(presentation))
      presentationFactory.reconcile(presentation)
    }
    revealedElements = revealed
    updateCaretPainting()
    presented.complete(Unit)
  }

  override fun dispose() {
    disposed = true
    presentation = null
    val cleanup = Runnable {
      if (!editor.isDisposed) runEditorUpdate { removeOwned(ownedRegions.keys.toList()) }
      if (caretDisabled && !editor.isDisposed) editor.setCaretEnabled(true)
      caretDisabled = false
      ownedRegions.clear()
    }
    val application = ApplicationManager.getApplication()
    if (ApplicationManager.getApplication().isDispatchThread) cleanup.run() else application.invokeLater(cleanup, ModalityState.any())
  }

  private fun currentPresentation(): MarkdownLivePreviewPresentation? {
    return presentation?.takeIf { it.documentVersion.matches(editor.document, project) }
  }

  private fun desiredRegions(
    presentation: MarkdownLivePreviewPresentation,
    revealed: Set<MarkdownLivePreviewElementPresentation>,
  ): Map<TextRange, MarkdownLivePreviewFold> {
    val regions = LinkedHashMap<TextRange, MarkdownLivePreviewFold>()
    for (element in presentation.elements) {
      if (element in revealed) continue
      element.folds.forEach { regions[it.range] = it }
    }
    return regions
  }

  private fun reconcileFoldRegions(
    desired: Map<TextRange, MarkdownLivePreviewFold>,
    rendererFolds: List<() -> Unit>,
  ) {
    val existing = LinkedHashMap<TextRange, OwnedFold>()
    val obsolete = ArrayList<OwnedFold>()
    for (owned in ownedRegions.values) {
      if (!owned.region.isValid) obsolete += owned
      else existing.put(owned.region.currentRange(), owned)?.let(obsolete::add)
    }
    val kept = LinkedHashMap<TextRange, OwnedFold>()
    val missing = LinkedHashMap<TextRange, MarkdownLivePreviewFold>()
    for ((range, wanted) in desired) {
      val owned = existing.remove(range)
      if (owned != null && wanted.isSame(owned.region)) {
        kept[range] = owned
      }
      else {
        if (owned != null) obsolete += owned
        missing[range] = wanted
      }
    }
    obsolete += existing.values
    val decorationChanges = LinkedHashSet<TextRange>()
    for (range in desired.keys) {
      val owned = kept[range] ?: continue
      if (owned.decorationSource !== desired.getValue(range).decoration) decorationChanges += range
    }
    if (obsolete.isEmpty() && missing.isEmpty() && decorationChanges.isEmpty()) {
      updateFoldRegions(emptyList(), rendererFolds = rendererFolds)
      return
    }
    ownedRegions.clear()
    ownedRegions.putAll(kept)
    updateFoldRegions(obsolete, missing, rendererFolds)
    val failed = reconcileDecorations(desired, missing.keys + decorationChanges).mapNotNull { ownedRegions.remove(it) }
    updateFoldRegions(failed)
  }

  /** Runs [body] in one inlay batch when it makes more than [INLAY_BATCH_THRESHOLD] decoration changes. */
  private fun changeDecorations(changeCount: Int, body: () -> Unit) {
    editor.inlayModel.execute(changeCount > INLAY_BATCH_THRESHOLD, body)
  }

  /** Updates the decorations at [ranges] in place where possible, and replaces the others. */
  private fun reconcileDecorations(
    desired: Map<TextRange, MarkdownLivePreviewFold>,
    ranges: Collection<TextRange>,
  ): List<TextRange> {
    val replaced = ArrayList<Pair<TextRange, OwnedFold>>()
    for ((range, owned) in ownedRegions) {
      if (range !in ranges) continue
      val wanted = desired.getValue(range).decoration
      if (wanted != null && owned.decoration?.update(wanted) == true) {
        owned.decorationSource = wanted
        continue
      }
      if (wanted != null || owned.decoration != null) replaced += range to owned
    }
    val changeCount = replaced.sumOf { [range, owned] ->
      (if (owned.decoration != null) 1 else 0) + (if (desired.getValue(range).decoration != null) 1 else 0)
    }
    val failed = ArrayList<TextRange>()
    changeDecorations(changeCount) {
      for ((range, owned) in replaced) {
        owned.disposeMountedDecoration()
        val wanted = desired.getValue(range).decoration ?: continue
        val decoration = wanted.create(owned.region)
        if (decoration == null) failed += range
        else {
          owned.decoration = decoration
          owned.decorationSource = wanted
        }
      }
    }
    return failed
  }

  private fun markCaretMoved() {
    caretMoved = true
    revealNow()
    updateCaretPainting()
  }

  /** Removes each owned fold that holds the character to delete, or ends right before it. Only a caret without a selection counts. */
  @RequiresEdt
  internal fun revealBeforeDeletion(forward: Boolean) {
    if (updating || editor.isDisposed || disposed) return
    val foldingModel = editor.foldingModel
    val ranges = editor.caretModel.allCarets.filterNot { it.hasSelection() }
      .flatMap { caret ->
        val deleted = if (forward) caret.offset else caret.offset - 1
        listOfNotNull(foldingModel.getCollapsedRegionAtOffset(deleted - 1), foldingModel.getCollapsedRegionAtOffset(deleted))
      }
      .mapNotNullTo(LinkedHashSet()) { region -> ownedRegions.entries.firstOrNull { it.value.region === region }?.key }
    if (ranges.isNotEmpty()) runEditorUpdate { removeOwned(ranges) }
  }

  private fun onCaretChanged(moved: Boolean) {
    if (moved && !updating && presented.isCompleted) caretMoved = true
    if (isMouseSelecting) return
    revealNow()
    updateCaretPainting()
    scheduleReconcile()
  }

  /**
   * Extends the mouse selection to the hidden `#` markers of each heading at its ends, if it holds all visible text of the heading.
   * Other hidden markup at the ends of the heading text, such as `**`, joins the selection too.
   * A selection of a part of the heading text stays as it is. A column selection and several carets also stay.
   */
  private fun selectHiddenHeadingMarkers() {
    val caret = editor.caretModel.allCarets.singleOrNull()?.takeIf { it.hasSelection() } ?: return
    val presentation = currentPresentation() ?: return
    val text = editor.document.immutableCharSequence
    val oldStart = caret.selectionStart
    val oldEnd = caret.selectionEnd
    var start = oldStart
    var end = oldEnd
    for (element in intersecting(presentation, oldStart, oldEnd)) {
      if (element.spec !is MarkdownLivePreviewSpec.Heading) continue
      val markers = element.folds.map { it.range }
      if (markers.isEmpty() || markers.any { ownedRegions[it]?.region?.isValid != true }) continue
      val opening = markers.first()
      val closing = markers.drop(1).lastOrNull()
      val lineEnd = element.spec.range.endOffset
      val textEnd = closing?.startOffset ?: (CharArrayUtil.shiftBackward(text, opening.endOffset, lineEnd - 1, " \t") + 1)
      if (oldStart > skipHiddenMarkup(opening.endOffset, textEnd) || oldEnd < skipHiddenMarkupBackward(textEnd, opening.endOffset)) continue
      start = minOf(start, opening.startOffset)
      end = maxOf(end, lineEnd)
    }
    if (start == oldStart && end == oldEnd) return
    val caretAtStart = caret.leadSelectionOffset == oldEnd
    caret.moveToOffset(if (caretAtStart) start else end)
    caret.setSelection(start, end)
  }

  /** Gives the offset of the first visible character from [start] to [end]. */
  private fun skipHiddenMarkup(start: Int, end: Int): Int {
    var offset = start
    while (offset < end) {
      offset = hiddenMarkupAt(offset)?.endOffset ?: return offset
    }
    return offset
  }

  /** Gives the offset after the last visible character from [start] to [end]. */
  private fun skipHiddenMarkupBackward(end: Int, start: Int): Int {
    var offset = end
    while (offset > start) {
      offset = hiddenMarkupAt(offset - 1)?.startOffset ?: return offset
    }
    return offset
  }

  /** Gives the collapsed fold at [offset] that shows nothing in place of its text. */
  private fun hiddenMarkupAt(offset: Int): FoldRegion? =
    editor.foldingModel.getCollapsedRegionAtOffset(offset)?.takeIf { it.placeholderText.isEmpty() }

  private fun updateCaretPainting() {
    val hide = !caretMoved && editor.caretModel.allCarets.any { isOnOwnedFold(it.offset) }
    if (hide && !caretDisabled) {
      caretDisabled = editor.setCaretEnabled(false)
    }
    else if (!hide && caretDisabled) {
      caretDisabled = false
      editor.setCaretEnabled(true)
    }
  }

  private fun isOnOwnedFold(offset: Int): Boolean {
    val region = editor.foldingModel.getCollapsedRegionAtOffset(offset) ?: return false
    return ownedRegions[region.currentRange()]?.region === region
  }

  /** Removes the regions of every element a caret or selection has just reached. */
  private fun revealNow() {
    if (isMouseSelecting || updating || editor.isDisposed || disposed) return
    val document = editor.document
    // While a bulk change runs, the fold tree is not maintained. During event handling the folding model
    // may still be catching up, since it is a document listener itself.
    if (document.isInBulkUpdate || document.isInEventsHandling) return
    if (!editor.isLivePreviewEnabled()) return
    val presentation = currentPresentation() ?: return
    val revealed = findRevealedElements(presentation)
    val newlyRevealed = revealed - revealedElements
    if (newlyRevealed.isEmpty()) return
    runEditorUpdate {
      removeOwned(newlyRevealed.flatMap { element -> element.folds.map { it.range } }, presentationFactory.prepareFolds(presentation))
      revealedElements = revealedElements + newlyRevealed
      presentationFactory.reconcile(presentation)
    }
  }

  /** Removes the owned folds and decorations at the current document [ranges], and applies the [rendererFolds]. */
  private fun removeOwned(ranges: Collection<TextRange>, rendererFolds: List<() -> Unit> = emptyList()) {
    val regions = ranges.mapNotNull { ownedRegions.remove(it) }
    if (regions.isNotEmpty() || rendererFolds.isNotEmpty()) {
      updateFoldRegions(regions, rendererFolds = rendererFolds)
    }
  }

  private fun removeAllOwned() {
    runEditorUpdate {
      removeOwned(ownedRegions.keys.toList())
      presentationFactory.reconcile(null)
    }
    revealedElements = emptySet()
    updateCaretPainting()
  }

  internal fun scheduleReconcile() {
    if (updating || reconcileScheduled || editor.isDisposed || disposed) return
    reconcileScheduled = true
    ApplicationManager.getApplication().invokeLater(
      {
        reconcileScheduled = false
        reconcileNow()
      },
      ModalityState.any(),
    )
  }

  /**
   * Finds the elements a caret or selection touches, and which therefore show their markup.
   *
   * Both ends count as touching, so a caret resting immediately after `**bold**` already reveals it. That
   * is what keeps a concealing region from ever sitting under a caret, which in turn keeps the platform
   * from pushing carets around or dropping selections that end on a region boundary.
   *
   * Every caret is considered, which covers multiple carets and column selection alike: a column selection
   * is one caret per visual line, each with its own selection.
   *
   * Until [caretMoved], a caret at the start of an element does not reveal it. So a file opens with the element at the caret rendered.
   */
  private fun findRevealedElements(presentation: MarkdownLivePreviewPresentation): Set<MarkdownLivePreviewElementPresentation> {
    val revealed = HashSet<MarkdownLivePreviewElementPresentation>()
    for (caret in editor.caretModel.allCarets) {
      val end = caret.selectionEnd
      intersecting(presentation, caret.selectionStart, end)
        .filterTo(revealed) { caretMoved || it.spec.range.startOffset < end }
    }
    return revealed
  }

  /** Returns the elements that intersect the closed interval [start], [end]. */
  private fun intersecting(
    presentation: MarkdownLivePreviewPresentation,
    start: Int,
    end: Int,
  ): Set<MarkdownLivePreviewElementPresentation> {
    val elements = presentation.elements
    val into = mutableSetOf<MarkdownLivePreviewElementPresentation>()
    var index = firstElementAfter(elements, end)
    val lowestStart = start - presentation.maxElementLength
    while (index-- > 0) {
      val element = elements[index]
      if (element.spec.range.startOffset < lowestStart) break
      if (element.spec.range.endOffset >= start) into.add(element)
    }
    return into
  }

  private fun firstElementAfter(elements: List<MarkdownLivePreviewElementPresentation>, offset: Int): Int {
    var low = 0
    var high = elements.size
    while (low < high) {
      val mid = (low + high) ushr 1
      if (elements[mid].spec.range.startOffset > offset) high = mid else low = mid + 1
    }
    return low
  }

  /**
   * Completes removal before creating replacement folds. Decorations are mounted after the folding batches.
   * The [rendererFolds] run at the end of the last batch, after the owned folds, so they add no batch of their own.
   */
  private fun updateFoldRegions(
    removed: Collection<OwnedFold>,
    added: Map<TextRange, MarkdownLivePreviewFold> = emptyMap(),
    rendererFolds: List<() -> Unit> = emptyList(),
  ) {
    changeDecorations(removed.count { it.decoration != null }) { removed.forEach(Disposer::dispose) }
    val rendererFoldsWithRemoval = added.isEmpty() && removed.isNotEmpty()
    if (removed.isNotEmpty()) {
      editor.foldingModel.runBatchFoldingOperation({
        for (owned in removed) {
          if (owned.region.isValid) editor.foldingModel.removeFoldRegion(owned.region)
        }
        if (rendererFoldsWithRemoval) rendererFolds.forEach { it() }
      }, false, false)
    }
    if (added.isNotEmpty() || !rendererFoldsWithRemoval && rendererFolds.isNotEmpty()) {
      editor.foldingModel.runBatchFoldingOperation({
        for ((range, wanted) in added) {
          val region = wanted.create(editor) ?: continue
          val owned = OwnedFold(region)
          Disposer.register(this, owned)
          ownedRegions[range] = owned
        }
        rendererFolds.forEach { it() }
      }, false, false)
    }
  }

  /**
   * Preserves each caret and the viewport across fold changes, decoration updates, and any failed decoration cleanup.
   * A viewport at the top of the document stays at the top.
   */
  private fun runEditorUpdate(body: () -> Unit) {
    val snapshot = editor.caretModel.allCarets.map { CaretSnapshot(it) }
    val update = Runnable {
      body()
      snapshot.forEach { it.restore() }
    }
    updating = true
    try {
      if (editor.scrollingModel.visibleAreaOnScrollingFinished.y == 0) {
        update.run()
        editor.scrollingModel.scrollVertically(0)
      }
      else {
        EditorScrollingPositionKeeper.perform(editor, false, update)
      }
    }
    finally {
      updating = false
    }
  }

  private class CaretSnapshot(private val caret: Caret) {
    private val offset = caret.offset
    private val selectionStart = caret.selectionStart
    private val selectionEnd = caret.selectionEnd
    private val hadSelection = caret.hasSelection()

    fun restore() {
      if (!caret.isValid) return
      if (caret.offset != offset) {
        caret.moveToOffset(offset)
      }
      if (hadSelection && (caret.selectionStart != selectionStart || caret.selectionEnd != selectionEnd)) {
        caret.setSelection(selectionStart, selectionEnd)
      }
    }
  }

  private class OwnedFold(val region: FoldRegion) : Disposable {
    var decoration: MarkdownLivePreviewMountedDecoration? = null
    var decorationSource: MarkdownLivePreviewFoldDecoration? = null

    fun disposeMountedDecoration() {
      val previous = decoration ?: return
      decoration = null
      decorationSource = null
      Disposer.dispose(previous)
    }

    override fun dispose() = disposeMountedDecoration()
  }

  companion object {
    private val KEY = Key.create<MarkdownLivePreviewReconciler>("markdown.live.preview.reconciler")

    /** The reconciler for [editor], attaching one on first use. Null in cases a reconciler can't be created. */
    @RequiresEdt
    fun getOrCreate(editor: Editor): MarkdownLivePreviewReconciler? {
      if (editor !is EditorEx || editor.isDisposed) return null
      val project = editor.project ?: return null
      editor.getUserData(KEY)?.let { return it }
      return MarkdownLivePreviewReconciler(project, editor).also {
        editor.putUserData(KEY, it)
        EditorUtil.disposeWithEditor(editor, it)
      }
    }

    fun getExisting(editor: Editor): MarkdownLivePreviewReconciler? = editor.getUserData(KEY)

    /** Suspends until [editor] shows live preview for the first time. Returns at once when [editor] can't have a reconciler. */
    suspend fun awaitPresentation(editor: Editor) {
      val reconciler = withContext(Dispatchers.EDT) { getOrCreate(editor) } ?: return
      reconciler.presented.await()
    }
  }
}

private fun FoldRegion.currentRange(): TextRange = TextRange(startOffset, endOffset)

/**
 * Delete and Backspace next to a pictured table show its source and change no text, see [MarkdownLivePreviewTableRenderer.revealAtEdge].
 * Otherwise they first show the folds at the deleted character, see [MarkdownLivePreviewReconciler.revealBeforeDeletion].
 */
internal abstract class MarkdownLivePreviewDeletionHandler(private val original: EditorActionHandler, private val forward: Boolean) : EditorActionHandler() {
  override fun doExecute(editor: Editor, caret: Caret?, dataContext: DataContext?) {
    if (editor.getUserData(TABLE_RENDERER)?.revealAtEdge(forward) == true) return
    MarkdownLivePreviewReconciler.getExisting(editor)?.revealBeforeDeletion(forward)
    original.execute(editor, caret, dataContext)
  }

  override fun isEnabledForCaret(editor: Editor, caret: Caret, dataContext: DataContext?): Boolean = original.isEnabled(editor, caret, dataContext)
}

internal class MarkdownLivePreviewDeleteHandler(original: EditorActionHandler) : MarkdownLivePreviewDeletionHandler(original, forward = true)

internal class MarkdownLivePreviewBackspaceHandler(original: EditorActionHandler) : MarkdownLivePreviewDeletionHandler(original, forward = false)
