// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.smartPointers

import com.intellij.codeInsight.multiverse.CodeInsightContext
import com.intellij.codeInsight.multiverse.withAllowedIrrelevantContexts
import com.intellij.lang.Language
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.impl.FrozenDocument
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.ProperTextRange
import com.intellij.openapi.util.Segment
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.UnfairTextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.impl.PsiDocumentManagerEx
import com.intellij.psi.impl.PsiManagerEx
import com.intellij.psi.impl.source.tree.mvcc.InternalPsiVersioning
import com.intellij.psi.impl.source.tree.mvcc.PsiVersionCleanable
import com.intellij.psi.impl.source.tree.mvcc.PsiVersionedField
import com.intellij.util.containers.VarHandleWrapper
import org.jetbrains.annotations.ApiStatus
import kotlin.concurrent.Volatile

/**
 * Tracks a regular PSI element inside a file via an [Identikit] (element type + optional anchor)
 * and text offsets. Offsets are kept in sync with document edits through [SmartPointerTracker].
 * The main workhorse of the hierarchy.
 */
@ApiStatus.Internal
open class SelfElementInfo internal constructor(
  range: ProperTextRange?,
  identikit: Identikit,
  containingPsiFile: PsiFile,
  val isForInjected: Boolean,
  manager: SmartPointerManagerEx?,
) : SmartPointerElementInfo, ContextAwareInfo, PsiVersionCleanable {

  /**
   * The [Identikit] that can be used to identify the actual element that the smart pointer references.
   */
  private val elementIdentikit: Identikit.ByType = when (identikit) {
    is Identikit.ByType -> identikit
    is Identikit.ByAnchor -> identikit.elementInfo
    else -> error("Unexpected type of identikit: $identikit")
  }

  /**
   * Versioned reference to [SelfElementState], see [com.intellij.psi.impl.source.tree.TreeElement] for reasoning of such storage.
   */
  @Volatile
  private var _state: Any? = null

  /** @see [com.intellij.psi.impl.source.tree.TreeElement.creationVersion] */
  private val creationVersion: Long = InternalPsiVersioning.getCurrentPsiVersion()

  init {
    storeState(range?.startOffset ?: -1, range?.endOffset ?: -1, identikit as? Identikit.ByAnchor, creationVersion)
  }

  /**
   * This anchor is used when the referenced element permits anchors, thus making the smart pointer more resilient to document commit.
   * If no anchor is used, then no semantical changes to a smart pointer will happen -- it would just behave worse on reparse.
   *
   * Invariant: `anchorIdentikit.elementInfo === elementIdentikit`
   */
  private val anchorIdentikit: Identikit.ByAnchor?
    get() = currentState()?.anchorIdentikit as Identikit.ByAnchor?

  @Volatile
  override var fileHolder: FileHolder = FileHolder.createInterned(containingPsiFile, manager)

  override val virtualFile: VirtualFile
    get() = fileHolder.virtualFile

  val psiRange: TextRange?
    get() = currentState().psiRange()

  internal fun currentState(): SelfElementState? = PsiVersionedField.get(_state, creationVersion)

  private fun storeState(
    startOffset: Int,
    endOffset: Int,
    anchorIdentikit: Identikit.ByAnchor?,
    version: Long = InternalPsiVersioning.getCurrentPsiVersion(),
  ) {
    val current = PsiVersionedField.get<SelfElementState>(_state, creationVersion, version)
    if ((current?.startOffset ?: -1) == startOffset && (current?.endOffset ?: -1) == endOffset && current?.anchorIdentikit === anchorIdentikit) {
      return
    }
    val newState = if (startOffset < 0 && anchorIdentikit == null) {
      null
    } else {
      SelfElementState(startOffset, endOffset, anchorIdentikit)
    }
    while (true) {
      val stored = _state
      val updated = PsiVersionedField.craftNewValue(stored, creationVersion, version, newState)
      if (updated === stored) return
      if (STATE_ACCESSOR.compareAndSet(this, stored, updated)) {
        if (PsiVersionedField.needsCleanup(updated)) {
          InternalPsiVersioning.recordVersionedChange(this)
        }
        return
      }
    }
  }

  override fun liveVersionChanged(minVersion: Long) {
    val stored = _state
    val cleaned = PsiVersionedField.craftCleanedUp(stored, creationVersion, minVersion)
    if (cleaned !== stored) {
      STATE_ACCESSOR.compareAndSet(this, stored, cleaned)
    }
  }

  fun switchToAnchor(element: PsiElement) {
    switchTo(element, findAnchor(element))
  }

  private fun findAnchor(element: PsiElement): Identikit.AnchorWithElement? {
    val language = elementIdentikit.fileLanguage ?: return null
    return Identikit.withAnchor(element, language)
  }

  private fun switchTo(element: PsiElement, anchorWithElement: Identikit.AnchorWithElement?) {
    if (anchorWithElement == null) {
      val range = element.textRange
      storeState(range?.startOffset ?: -1, range?.endOffset ?: -1, null)
      return
    }

    if (InternalPsiVersioning.isInsideVersioningButNotLocks()) {
      // this code executes during document commit. In isolated timelines, we avoid transition to anchors, thus obtaining better isolation
      thisLogger().error("Switching to anchorIdentikit is not permitted in isolated timelines")
    }
    assert(anchorWithElement.identikit.elementInfo === elementIdentikit)
    val range = anchorWithElement.anchorElement.textRange
    storeState(range?.startOffset ?: -1, range?.endOffset ?: -1, anchorWithElement.identikit)
  }

  fun updateRangeToPsi(pointerRange: Segment, cachedElement: PsiElement): Boolean {
    val anchorWithElement = findAnchor(cachedElement)
    val range = (anchorWithElement?.anchorElement ?: cachedElement).textRange
    if (range == null || !range.intersects(pointerRange)) {
      return false
    }
    switchTo(cachedElement, anchorWithElement)
    return true
  }

  fun setRange(range: Segment?) {
    storeState(range?.startOffset ?: -1, range?.endOffset ?: -1, anchorIdentikit)
  }

  fun hasRange(): Boolean = currentState()?.hasRange == true

  private val actualIdentikit: Identikit
    get() = anchorIdentikit ?: elementIdentikit

  val isGreedy: Boolean
    get() = isGreedy(currentState())

  /** Returns [isGreedy] for [state], which is a state of this info. */
  internal fun isGreedy(state: SelfElementState?): Boolean = isForInjected || (state?.anchorIdentikit ?: elementIdentikit).isForPsiFile()

  override val documentToSynchronize: Document?
    get() = ourFileDocManager.getCachedDocument(virtualFile)

  override fun restoreElement(manager: SmartPointerManagerEx): PsiElement? =
    restoreElement(manager, InternalPsiVersioning.isInsideVersioningButNotLocks())

  internal fun restoreElement(manager: SmartPointerManagerEx, insideVersioning: Boolean): PsiElement? {
    val segment = getPsiRange(manager) ?: return null
    val file = restoreFile(manager, insideVersioning)?.takeIf { it.isValid } ?: return null
    return actualIdentikit.findPsiElement(file, segment.startOffset, segment.endOffset)
  }

  override fun getPsiRange(manager: SmartPointerManagerEx): TextRange? = calcPsiRange()

  private fun calcPsiRange(): TextRange? = psiRange

  override fun restoreFile(manager: SmartPointerManagerEx): PsiFile? =
    restoreFile(manager, InternalPsiVersioning.isInsideVersioningButNotLocks())

  internal fun restoreFile(manager: SmartPointerManagerEx, insideVersioning: Boolean): PsiFile? {
    val language = elementIdentikit.fileLanguage ?: return null
    val holder = fileHolder
    if (insideVersioning) {
      return restoreFileInVersionedEnvironment(holder, manager.project, language)
    }

    val vfile = restoreVFile(holder.virtualFile)
    val tracker = SmartPointerManagerEx.getInstanceEx(manager.project).getTracker(holder.virtualFile)

    if (vfile == null) {
      fileHolder = FileHolder.createInterned(holder.virtualFile, null, tracker)
      return null
    }
    tracker?.revalidate(vfile, manager)
    return restoreFileFromVirtual({ fileHolder }, manager.project, language, manager.getTracker(vfile))
  }

  override fun cleanup() {
    setRange(null)
  }

  override fun elementHashCode(): Int = virtualFile.hashCode() + elementIdentikit.hashCode() * 31

  override fun pointsToTheSameElementAs(other: SmartPointerElementInfo, manager: SmartPointerManagerEx): Boolean {
    if (other !is SelfElementInfo) {
      return false
    }
    if (virtualFile != other.virtualFile || elementIdentikit !== other.elementIdentikit) return false

    val checkRanges: () -> Boolean = {
      val range1 = getPsiRange(manager)
      val range2 = other.getPsiRange(manager)
      range1 != null && range2 != null && range1.startOffset == range2.startOffset && range1.endOffset == range2.endOffset
    }

    return if (InternalPsiVersioning.isInsideVersioningButNotLocks()) {
      checkRanges()
    } else {
      runReadActionBlocking { checkRanges() }
    }
  }

  override fun getRange(manager: SmartPointerManagerEx): Segment? {
    val state = currentState()
    if (state != null && state.hasRange) {
      val document = documentToSynchronize
      if (document != null) {
        val documentManager = manager.psiDocumentManager
        val events = documentManager.getEventsSinceCommit(document)
        if (!events.isEmpty()) {
          val tracker = manager.getTracker(virtualFile)
          if (tracker != null) {
            return tracker.getUpdatedRange(this, state, documentManager.getLastCommittedDocument(document) as FrozenDocument, events)
          }
        }
      }
    }
    return state.psiRange()
  }

  override fun toString(): String {
    return "psi:range=" + calcPsiRange() + ",elementIdentikit=" + elementIdentikit + ",anchorIdentikit=" + anchorIdentikit
  }

  companion object {
    @Suppress("ApplicationServiceAsStaticFinalFieldOrProperty")
    private val ourFileDocManager = FileDocumentManager.getInstance()

    private val STATE_ACCESSOR = VarHandleWrapper.getFactory().create(SelfElementInfo::class.java, "_state", Any::class.java)

    @JvmStatic
    internal fun restoreFileFromVirtual(
      fileHolder: () -> FileHolder,
      project: Project,
      language: Language,
      tracker: SmartPointerTracker?,
    ): PsiFile? {
      return runReadActionBlocking {
        if (project.isDisposed()) return@runReadActionBlocking null

        val vfile = restoreVFile(fileHolder().virtualFile) ?: return@runReadActionBlocking null

        // updates file-holders for all pointers of the file
        val smartPointerManager = SmartPointerManagerEx.getInstanceEx(project)
        tracker?.revalidate(vfile, smartPointerManager)

        val context = fileHolder().context ?: return@runReadActionBlocking null
        restoreFileFromVirtual(vfile, project, language, context)
      }
    }

    /**
     * Finds the root of [language] in the view provider of [virtualFile], as a file smart pointer restores it.
     *
     * An invalid [virtualFile] is replaced by the child of the same name in its valid parent.
     * [Language.ANY] means the base language of the view provider.
     * A null [context] means any code insight context, as [PsiManager.findFile] without a context finds.
     */
    @JvmStatic
    @ApiStatus.Internal
    fun restoreFileFromVirtual(virtualFile: VirtualFile, project: Project, language: Language, context: CodeInsightContext?): PsiFile? {
      return runReadActionBlocking {
        if (project.isDisposed()) return@runReadActionBlocking null

        val vfile = restoreVFile(virtualFile) ?: return@runReadActionBlocking null
        val manager = PsiManager.getInstance(project)
        val file = if (context == null) {
          manager.findFile(vfile)
        }
        else {
          withAllowedIrrelevantContexts { manager.findFile(vfile, context) }
        } ?: return@runReadActionBlocking null
        val effectiveLanguage = if (language === Language.ANY) file.viewProvider.baseLanguage else language
        file.viewProvider.getPsi(effectiveLanguage)
      }
    }

    @JvmStatic
    internal fun restoreFileInVersionedEnvironment(
      fileHolder: FileHolder,
      project: Project,
      language: Language,
    ): PsiFile? {
      if (project.isDisposed()) return null
      val context = fileHolder.context ?: return null
      val viewProvider = withAllowedIrrelevantContexts {
        val manager = PsiManagerEx.getInstanceEx(project)
        val file = fileHolder.virtualFile
        if (file.isValid) manager.findViewProvider(file, context) else manager.fileManager.findCachedViewProvider(file, context)
      } ?: return null
      val effectiveLanguage = if (language === Language.ANY) viewProvider.baseLanguage else language
      return viewProvider.getPsi(effectiveLanguage)
    }

    /**
     * The range of the whole text of [virtualFile], or null for an invalid file or a file with no document.
     * Inside a versioned environment, it uses only a cached document and does not read the content of [virtualFile].
     */
    @JvmStatic
    @ApiStatus.Internal
    fun fileRange(virtualFile: VirtualFile): Segment? {
      if (InternalPsiVersioning.isInsideVersioningButNotLocks()) {
        val document = FileDocumentManager.getInstance().getCachedDocument(virtualFile) ?: return null
        return TextRange.from(0, document.textLength)
      }
      if (!virtualFile.isValid()) return null

      val document = FileDocumentManager.getInstance().getDocument(virtualFile) ?: return null
      return TextRange.from(0, document.textLength)
    }

    /**
     * The range of the whole committed text of [virtualFile]. With no cached document, it is [fileRange].
     */
    @JvmStatic
    @ApiStatus.Internal
    fun filePsiRange(project: Project, virtualFile: VirtualFile): Segment? {
      val currentDoc = FileDocumentManager.getInstance().getCachedDocument(virtualFile)
      val committedDoc = currentDoc?.let { (PsiDocumentManager.getInstance(project) as PsiDocumentManagerEx).getLastCommittedDocument(it) }
      return if (committedDoc == null) fileRange(virtualFile) else TextRange(0, committedDoc.textLength)
    }

    @JvmStatic
    internal fun restoreDirectoryFromVirtual(virtualFile: VirtualFile, project: Project): PsiDirectory? {
      return runReadActionBlocking {
        if (project.isDisposed()) return@runReadActionBlocking null
        val child = restoreVFile(virtualFile)?.takeIf { it.isValid } ?: return@runReadActionBlocking null
        val file = PsiManager.getInstance(project).findDirectory(child)?.takeIf { it.isValid }
        file
      }
    }

    /**
     * Replaces an invalid [virtualFile] with the child of the same name in its valid parent.
     */
    private fun restoreVFile(virtualFile: VirtualFile): VirtualFile? {
      if (virtualFile.isValid()) {
        return virtualFile
      }

      val vParent = virtualFile.parent?.takeIf { it.isValid } ?: return null
      return vParent.findChild(virtualFile.name)
    }

    @JvmStatic
    fun calcActualRangeAfterDocumentEvents(
      containingFile: PsiFile,
      document: Document,
      segment: Segment,
      isSegmentGreedy: Boolean,
    ): Segment? {
      val project = containingFile.project
      val documentManager = PsiDocumentManager.getInstance(project) as PsiDocumentManagerEx
      val events = documentManager.getEventsSinceCommit(document).ifEmpty { return null }

      // the contract: a range is inferred only for a file that holds tracked pointers
      val pointerManager = SmartPointerManagerEx.getInstanceEx(project)
      if (pointerManager.getTracker(containingFile.viewProvider.virtualFile) == null) return null

      return MarkerCache.getUpdatedRange(
        segment = segment,
        isSegmentGreedy = isSegmentGreedy,
        frozen = documentManager.getLastCommittedDocument(document) as FrozenDocument,
        events = events
      )
    }
  }
}

/**
 * The committed range and the anchor of a [SelfElementInfo] in one PSI version.
 * The start offset is -1 when the info has no range.
 */
internal class SelfElementState(
  val startOffset: Int,
  val endOffset: Int,
  /** An [Identikit.ByAnchor], or `null`. */
  val anchorIdentikit: Identikit?,
) {
  val hasRange: Boolean
    get() = startOffset >= 0
}

private fun SelfElementState?.psiRange(): TextRange? = if (this != null && hasRange) UnfairTextRange(startOffset, endOffset) else null
