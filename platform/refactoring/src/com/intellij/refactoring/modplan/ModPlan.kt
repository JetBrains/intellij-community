// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan

import com.intellij.injected.editor.DocumentWindow
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.FutureVirtualFile
import com.intellij.modcommand.ModCommand
import com.intellij.modcommand.ModCompositeCommand
import com.intellij.modcommand.ModCreateFile
import com.intellij.modcommand.ModDeleteFile
import com.intellij.modcommand.ModMoveFile
import com.intellij.modcommand.ModNavigate
import com.intellij.modcommand.ModNothing
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcommand.ModStartRename
import com.intellij.modcommand.ModUpdateFileText
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileTypes.FileTypeRegistry
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileVisitor
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiLanguageInjectionHost
import com.intellij.psi.SmartPsiFileRange
import com.intellij.psi.codeStyle.CommonCodeStyleSettings.IndentOptions
import com.intellij.psi.createSmartFileRange
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.PsiUtilCore
import com.intellij.refactoring.modplan.ModPlan.Companion.createMarkers
import com.intellij.refactoring.modplan.ModPlan.Companion.findCopy
import com.intellij.refactoring.modplan.ModPlan.Companion.findInjectedCopy
import com.intellij.refactoring.modplan.ModPlan.Companion.toCommand
import com.intellij.util.IncorrectOperationException
import com.intellij.util.concurrency.annotations.RequiresReadLock
import org.jetbrains.annotations.NonNls
import java.util.function.BiConsumer
import java.util.function.Consumer
import java.util.function.Supplier

/**
 * The result of [ModPlanRefactoring.plan]: a [RefusedPlan], or what the refactoring would do and the execution that does it.
 *
 * The PSI elements of a plan are physical and valid only inside the read action that built the plan.
 */
sealed interface ModPlan {
  /**
   * Why a ModPlan refactoring cannot run at all: the plan of a refactoring that can do nothing.
   *
   * @property location the place of the element that caused the refusal; null if the element is gone
   * @property message the explanation of the refusal for the user, as the language or the platform gives it; null if there is none
   */
  class RefusedPlan(
    val reason: ModPlanAnalysisResult.RefusedReason,
    val location: SmartPsiFileRange?,
    val message: @NlsContexts.DialogMessage String?,
  ) : ModPlan {
    /**
     * @param element the element that caused the refusal; null if it is gone
     */
    @RequiresReadLock
    constructor(reason: ModPlanAnalysisResult.RefusedReason, element: PsiElement?, message: @NlsContexts.DialogMessage String?) :
      this(reason, element?.createSmartFileRange(), message)
  }

  /**
   * @property conflicts the conflicts of the refactoring, and the non-code usages of the changed elements, such as comments and strings;
   * they are never edited, see [ModPlanConflicts.nonCodeUsages]
   * @property execution what [ModPlanExecutor] runs; its [ModPlanExecution.affectedFiles] are the files that change
   * @property usages the places that the execution changes, which a preview shows and the user may exclude, see
   * [ModPlanRefactoring.EXCLUDED_USAGES]; empty if the refactoring shows none
   * @property writeEvents what the write tells the listeners, see [ModPlanExecutor.execute]. It runs in the command of the writes, before
   * the writes, so it keeps smart pointers, not PSI.
   */
  class AcceptedPlan internal constructor(
    val conflicts: ModPlanConflicts,
    val execution: ModPlanExecution,
    val usages: List<SmartPsiFileRange>,
    val writeEvents: Supplier<ModPlanRefactoring.WriteEvent>,
  ) : ModPlan {
    /**
     * @return this plan whose execution ends with [rename] instead of its navigation, such as the inplace rename of a name that the plan
     * gave a start value; the range of [rename] is in the text after the writes
     */
    fun withRename(rename: ModStartRename): AcceptedPlan =
      AcceptedPlan(conflicts, ModPlanExecution(execution.project, execution.commandName, execution.refactoringId, execution.writes, rename,
                                               execution.trashDeletedFiles), usages, writeEvents)
  }

  companion object {
    /**
     * The plan of [edits] with [conflicts]: [toCommand] converts the edits into the writes of the execution. The caller left out the
     * edits of the excluded usages, see [ModPlanRefactoring.EXCLUDED_USAGES]. Called in the analysis read action.
     *
     * @param edits the edits of the refactoring, see [toCommand]
     * @param usages the places that the edits change, see [AcceptedPlan.usages]
     * @param filesForListeners the files whose copies the [ModPlanRefactoringListener]s get, if the edits change them; null for each
     * changed file. For example, the rename gives the files that the legacy [com.intellij.refactoring.RefactoringHelper]s clean: the files
     * of the code usages and the file of the renamed element. A file of a related rename with no usage keeps its unused imports there.
     * @return a [AcceptedPlan], or a [ModPlanAnalysisResult.RefusedReason.EDIT_FAILED] refusal if an edit failed, see [toCommand]
     */
    @JvmStatic
    @JvmOverloads
    @RequiresReadLock
    fun createPlan(edits: List<ModPlanEdit>, conflicts: ModPlanConflicts,
                   commandName: @NlsContexts.Command String, refactoringId: @NonNls String, anchor: PsiElement,
                   trashDeletedFiles: Boolean, usages: List<SmartPsiFileRange> = emptyList(),
                   writeEvents: Supplier<ModPlanRefactoring.WriteEvent> = Supplier { ModPlanRefactoring.WriteEvent.DEFAULT },
                   filesForListeners: Collection<PsiFile>? = null): ModPlan {
      val virtualFilesForListeners = filesForListeners?.mapNotNullTo(HashSet()) { it.virtualFile }
      val command = toCommand(edits, anchor, virtualFilesForListeners)
                    ?: return RefusedPlan(ModPlanAnalysisResult.RefusedReason.EDIT_FAILED, anchor, null)
      val commands = command.unpack().filterNot { it is ModNothing || it is ModUpdateFileText && it.isEmpty }.distinct()
      val fileWrites = commands.filterNot { it is ModNavigate }
      val navigation = commands.firstNotNullOfOrNull { it as? ModNavigate }
      val execution = ModPlanExecution(anchor.project, commandName, refactoringId, fileWrites, navigation, trashDeletedFiles)
      return AcceptedPlan(conflicts, execution, usages, writeEvents)
    }

    /** A write that runs among the PSI writes, in the order of the edits, on the writable copies of [elements]. */
    private sealed interface OrderedWrite {
      val elements: List<PsiElement>
    }

    /** A write on the copies of [elements], which the engine hands to [write] in the same order. */
    private class PsiWrite(override val elements: List<PsiElement>, val write: Consumer<in List<PsiElement>>) : OrderedWrite

    /** A [ModPlanEdit.UpdateRange] as the engine writes it: [action] gets the copy of [file] and the range that [range] has then. */
    private class RangeWrite(val file: PsiFile, val range: TextRange, val action: BiConsumer<in PsiFile, in TextRange>) : OrderedWrite {
      override val elements: List<PsiElement> get() = listOf(file)
    }

    /** A [ModPlanEdit.ReplaceText] as the engine writes it: [range] of the copy of [file] gets [newText]. */
    private class TextWrite(val file: PsiFile, val range: TextRange, val newText: String)

    /**
     * Converts [edits] into one [ModCommand] on non-physical copies: the PSI edits run in their order in one updater, then the text
     * replacements, then the [ModPlanRefactoringListener]s run on the changed files; the file edits follow as file writes. An edit inside
     * a deleted file is skipped.
     *
     * @param anchor the element the refactoring was invoked on; the command is built for its file; if it has no file or a binary file, for
     * the file of the first edit that has one
     * @param filesForListeners the files whose copies the listeners get; null for each changed file, see [createPlan]
     * @return the file writes as one command; null if an edit cannot be written
     */
    @RequiresReadLock
    private fun toCommand(edits: List<ModPlanEdit>, anchor: PsiElement, filesForListeners: Set<VirtualFile>?): ModCommand? {
      val deletedFiles = edits.filterIsInstance<ModPlanEdit.Delete>().map { it.file() }
      if (deletedFiles.any { !it.isValid }) return null
      // A file that moves out of a deleted directory keeps its updates, as a file of a directory that the move leaves empty.
      val movedFiles = edits.filterIsInstance<ModPlanEdit.Move>().map { it.file() }
      val writtenFiles = HashSet<VirtualFile>()
      val fileWrites = ArrayList<ModCommand>()
      val psiWrites = ArrayList<OrderedWrite>()
      val textWrites = ArrayList<TextWrite>()
      for (edit in edits) {
        when (edit) {
          is ModPlanEdit.Update -> {
            val write = mapUpdate(edit) ?: return null
            if (!write.elements.all {
                val file = PsiUtilCore.getVirtualFile(it)
                isInsideFiles(file, it is PsiFileSystemItem, deletedFiles) && !isInsideFiles(file, false, movedFiles)
              }) {
              psiWrites.add(write)
            }
          }
          is ModPlanEdit.UpdateRange -> {
            val file = edit.place().containingFile ?: return null
            val range = edit.place().range ?: return null
            val virtualFile = file.virtualFile
            if (!isInsideFiles(virtualFile, false, deletedFiles) || isInsideFiles(virtualFile, false, movedFiles)) {
              psiWrites.add(RangeWrite(file, TextRange.create(range), edit.action()))
            }
          }
          is ModPlanEdit.ReplaceText -> {
            val file = edit.place().containingFile ?: return null
            val range = edit.place().range ?: return null
            val virtualFile = file.virtualFile
            if (!isInsideFiles(virtualFile, false, deletedFiles) || isInsideFiles(virtualFile, false, movedFiles)) {
              textWrites.add(TextWrite(file, TextRange.create(range), edit.newText()))
            }
          }
          is ModPlanEdit.Delete -> {
            if (!isInsideFiles(edit.file(), true, deletedFiles) && writtenFiles.add(edit.file())) {
              fileWrites.add(ModDeleteFile(edit.file()))
            }
          }
          is ModPlanEdit.Create -> {
            val fileType = FileTypeRegistry.getInstance().getFileTypeByFileName(edit.name())
            fileWrites.add(ModCreateFile(FutureVirtualFile(edit.parent(), edit.name(), fileType), ModCreateFile.Text(edit.text())))
          }
          is ModPlanEdit.CreateBinary -> {
            val fileType = FileTypeRegistry.getInstance().getFileTypeByFileName(edit.name())
            fileWrites.add(ModCreateFile(FutureVirtualFile(edit.parent(), edit.name(), fileType), ModCreateFile.Binary(edit.bytes())))
          }
          is ModPlanEdit.CreateDirectory -> {
            fileWrites.add(ModCreateFile(edit.directory(), ModCreateFile.Directory()))
          }
          is ModPlanEdit.Navigate -> {
            fileWrites.add(ModNavigate(edit.file(), edit.selectionStart(), edit.selectionEnd(), edit.caret()))
          }
          is ModPlanEdit.Move -> {
            val fileType = if (edit.file().isDirectory) {
              null
            }
            else {
              edit.file().fileType
            }
            fileWrites.add(ModMoveFile(edit.file(), FutureVirtualFile(edit.targetDirectory(), edit.newName(), fileType)))
          }
        }
      }

      val anchorFile = anchor.containingFile?.takeUnless { it.fileType.isBinary }
                       ?: psiWrites.firstNotNullOfOrNull { write -> write.elements.firstNotNullOfOrNull { it.containingFile } }
                       ?: textWrites.firstOrNull()?.file
      val psiCommand = psiCommand(psiWrites, textWrites, anchorFile, filesForListeners) ?: return null
      return fileWrites.fold(psiCommand) { command, nextCommand -> command.andThen(nextCommand) }
    }

    /**
     * @return the update as the engine writes it; null if an element is gone, has no file, or is a light element whose source is of
     * another class
     */
    private fun mapUpdate(edit: ModPlanEdit.Update): PsiWrite? {
      val liveElements = edit.pointers().mapNotNull { it.element }
      if (liveElements.size != edit.pointers().size) return null
      val elements = liveElements.map { sourceOf(it) }
      if (elements.any { it !is PsiDirectory && it.containingFile == null } ||
          liveElements.zip(elements).any { [lightElement, source] -> lightElement.javaClass != source.javaClass }) {
        return null
      }
      return PsiWrite(elements, edit.action())
    }

    /**
     * The text replacements and the [RangeWrite]s follow the PSI writes by range markers in the documents of the copies. The markers exist
     * before the first write. A [RangeWrite] runs among the PSI writes. The text replacements are written after the PSI writes, in the
     * document, from the last place of a file to the first.
     *
     * @param filesForListeners the files whose copies the listeners get; null for each changed file, see [createPlan]
     * @return nop if there is nothing to write in the files; null if there is, and no file to build the command for
     */
    private fun psiCommand(writes: List<OrderedWrite>, textWrites: List<TextWrite>, anchor: PsiFile?,
                           filesForListeners: Set<VirtualFile>?): ModCommand? {
      if (writes.isEmpty() && textWrites.isEmpty()) return ModCommand.nop()
      if (anchor == null) return null
      return ModCommand.psiUpdate(ActionContext.from(null, anchor)) { updater ->
        val copies = writes.map { write -> write.elements.map { findCopy(updater, it) } }
        val markersOfWrites = writes.mapIndexed { index, write -> createMarkers(write, copies[index]) }
        val textCopies = textWrites.map { updater.getWritable(it.file) }
        val textMarkersByDocument = textWrites.zip(textCopies) { write, copy -> createMarker(copy, write.range) to write.newText }
          .groupBy { (marker, _) -> marker.document }
        val files = (copies.flatten().mapNotNull { it.containingFile } + textCopies).distinct()
        keepIndentOfFiles(updater, copies.flatten())
        writes.forEachIndexed { index, write -> writeAt(write, copies[index], markersOfWrites[index]) }
        replaceTexts(anchor.project, textMarkersByDocument)
        for (file in files) {
          if (file.isValid && (filesForListeners == null || file.originalFile.virtualFile in filesForListeners)) {
            ModPlanRefactoringListener.runAfterEdits(file)
          }
        }
      }
    }

    private fun createMarker(copy: PsiFile, range: TextRange): RangeMarker {
      val document = copy.viewProvider.document ?: throw IllegalStateException("No document of $copy")
      return document.createRangeMarker(range)
    }

    /**
     * @return a marker for each element of [write] in its copy of [copies]: the range of a [RangeWrite], and an element of an injected
     * fragment in the copy of its host, see [findCopy]; null for another element, which its copy holds as it is
     */
    private fun createMarkers(write: OrderedWrite, copies: List<PsiElement>): List<RangeMarker?> {
      return when (write) {
        // injectedToHost keeps the range of a file that is not injected.
        is RangeWrite -> {
          val range = InjectedLanguageManager.getInstance(write.file.project).injectedToHost(write.file, write.range)
          listOf(createMarker(copies[0].containingFile, range))
        }
        is PsiWrite -> write.elements.zip(copies) { element, copy ->
          val injectionManager = InjectedLanguageManager.getInstance(element.project)
          element.containingFile?.takeIf { injectionManager.isInjectedFragment(it) }?.let { file ->
            createMarker(copy as PsiFile, injectionManager.injectedToHost(file, element.textRange))
          }
        }
      }
    }

    /**
     * Writes [write] on [copies] at [markers], see [createMarkers]. Another edit may already have removed the element, such as a usage that
     * deletes its parent or an edit that replaces the deleted element: there is nothing left to write.
     */
    private fun writeAt(write: OrderedWrite, copies: List<PsiElement>, markers: List<RangeMarker?>) {
      // An earlier write can leave the document of a marker blocked.
      for ([marker, copy] in markers.zip(copies)) {
        marker?.let { PsiDocumentManager.getInstance(copy.project).doPostponedOperationsAndUnblockDocument(it.document) }
      }
      if (copies.any { !it.isValid } || markers.any { it != null && !it.isValid }) return
      when (write) {
        is PsiWrite -> write.write.accept(write.elements.indices.map { index ->
          markers[index]?.let { findElementAt(copies[index], it, write.elements[index]) } ?: copies[index]
        })
        is RangeWrite -> {
          val [file, range] = findPlace(copies[0], markers[0]!!, write.file)
          write.action.accept(file, range)
        }
      }
    }

    /** Writes the new texts at their markers, from the last place of a document to the first. */
    private fun replaceTexts(project: Project, markersByDocument: Map<Document, List<Pair<RangeMarker, String>>>) {
      val documentManager = PsiDocumentManager.getInstance(project)
      for ([document, markers] in markersByDocument) {
        documentManager.doPostponedOperationsAndUnblockDocument(document)
        markers.filter { (marker, _) -> marker.isValid }.sortedByDescending { (marker, _) -> marker.startOffset }
          .distinctBy { (marker, _) -> marker.startOffset }
          .forEach { (marker, newText) -> document.replaceString(marker.startOffset, marker.endOffset, newText) }
        documentManager.commitDocument(document)
      }
    }

    /**
     * The editor detects the indent of a file and keeps it with the document, but it ignores a copy, which is not a physical file. Then the
     * formatter of an edit in the copy sets the indent of the style of the project, and the lines that it touches differ from the lines
     * around them. The copy takes the indent that the document of the file has; if no editor detected it, as in the language server, the
     * indent is detected now, see [ModPlanIndentDetector].
     */
    private fun keepIndentOfFiles(updater: ModPsiUpdater, copies: List<PsiElement>) {
      for (copyFile in copies.mapNotNull { it.containingFile }.distinct()) {
        val originalFile = updater.getOriginalFile(copyFile)
        val options = originalFile.viewProvider.document?.let { IndentOptions.retrieveFromAssociatedDocument(it) }
                      ?: ModPlanIndentDetector.getInstance()?.detectIndentOptions(originalFile)
                      ?: continue
        copyFile.viewProvider.document?.let { options.associateWithDocument(it) }
      }
    }

    /** @return the copy that [element] is written on: the host copy for an element of an injected fragment, see [findInjectedCopy] */
    private fun findCopy(updater: ModPsiUpdater, element: PsiElement): PsiElement {
      val host = element.containingFile?.let { InjectedLanguageManager.getInstance(element.project).getInjectionHost(it)?.containingFile }
      return updater.getWritable(host ?: element)
    }

    /**
     * @return the file to write at [marker] of [copy], and the range of the marker in it: for an injected [file], the fragment that the
     * host copy injects, see [findInjectedCopy]; else [copy]
     */
    private fun findPlace(copy: PsiElement, marker: RangeMarker, file: PsiFile): Pair<PsiFile, TextRange> {
      return if (InjectedLanguageManager.getInstance(file.project).isInjectedFragment(file)) {
        findInjectedCopy(copy as PsiFile, marker.textRange, file)
      }
      else {
        (copy as PsiFile) to marker.textRange
      }
    }

    /** @return the element of the class of [element], an element of an injected fragment, at [marker] in the fragment of [hostCopy] */
    private fun findElementAt(hostCopy: PsiElement, marker: RangeMarker, element: PsiElement): PsiElement {
      val [fragmentCopy, range] = findInjectedCopy(hostCopy as PsiFile, marker.textRange, element.containingFile)
      return PsiTreeUtil.findElementOfClassAtRange(fragmentCopy, range.startOffset, range.endOffset, element.javaClass)
             ?: throw IncorrectOperationException("No ${element.javaClass.simpleName} at $range in $fragmentCopy")
    }

    /**
     * The copy that [ModPsiUpdater.getWritable] gives for an injected fragment is a file of its own, with no host, so it lacks a reference
     * that its injection host provides, such as the file variable of an HTTP request in `GET https://{{host}}/products`. A range write and
     * a PSI write in a fragment are written on the fragment that the copy of the host injects, which writes through to the host copy.
     * Both go there: the own copy would write its whole text over the host, with the old text of a range written before, such as the
     * references of a JPQL alias `select o from Order o` written before its declaration.
     *
     * @return the fragment that [hostCopy] injects at [hostRange], with the language of [fragment], and the range of [hostRange] in it
     */
    private fun findInjectedCopy(hostCopy: PsiFile, hostRange: TextRange, fragment: PsiFile): Pair<PsiFile, TextRange> {
      val host = PsiTreeUtil.getParentOfType(hostCopy.findElementAt(hostRange.startOffset), PsiLanguageInjectionHost::class.java, false)
      var fragmentCopy: Pair<PsiFile, TextRange>? = null
      if (host != null) {
        InjectedLanguageManager.getInstance(hostCopy.project).enumerate(host) { injected, _ ->
          val document = injected.viewProvider.document as? DocumentWindow
          if (fragmentCopy == null && injected.language == fragment.language && document != null &&
              document.containsRange(hostRange.startOffset, hostRange.endOffset)) {
            fragmentCopy = injected to TextRange(document.hostToInjected(hostRange.startOffset), document.hostToInjected(hostRange.endOffset))
          }
        }
      }
      return fragmentCopy ?: throw IncorrectOperationException("No fragment of ${fragment.language} at $hostRange in $hostCopy")
    }

    /** A light element is written through its source, as its own `delete` does; a physical element is written as it is. */
    private fun sourceOf(element: PsiElement): PsiElement {
      if (element.isPhysical) return element
      val source = element.navigationElement
      return if (source !== element && source.isPhysical) source else element
    }

    /**
     * Whether [file] is one of [files] or is in one of them; with [strict], only whether it is in one of them. An edit inside a
     * deleted element is not checked here: the write skips it, because its copy is not valid after the element is deleted.
     */
    private fun isInsideFiles(file: VirtualFile?, strict: Boolean, files: List<VirtualFile>): Boolean {
      return file != null && files.any { VfsUtilCore.isAncestor(it, file, strict) }
    }
  }
}

/**
 * The file writes of a refactoring, ready to be applied by [ModPlanExecutor]; [ModPlan.createPlan] converts the [ModPlanEdit]s of the
 * refactoring into them. It is built in the read action that analyzed the refactoring, so the executor can later detect that the files
 * changed since.
 *
 * @property commandName the name of the command that writes, for the undo and for a button that runs the refactoring
 * @property project the project of the writes, see [ModPlanExecutor]
 * @property refactoringId the id of the refactoring events
 * @property writes the writes, in the order of the edits, see [ModPlan.createPlan]
 * @property navigation the file to open after the writes, see [ModPlanEdit.Navigate], or the rename to start, see
 * [ModPlan.AcceptedPlan.withRename]; it is not one of the [writes]
 * @property trashDeletedFiles whether the deleted files go to the trash, see [ModPlan.createPlan]
 */
class ModPlanExecution internal constructor(
  internal val project: Project,
  val commandName: @NlsContexts.Command String,
  internal val refactoringId: @NonNls String,
  internal val writes: List<ModCommand>,
  internal val navigation: ModCommand?,
  internal val trashDeletedFiles: Boolean,
) {
  /** Every existing file that the execution writes, in the order of the writes; a created file is not one of them. */
  val affectedFiles: List<VirtualFile> = writes.filter { it !is ModCreateFile }.map { writtenFile(it) }.distinct()

  /**
   * The writes as one command: for a preview, for an interactive client, or to join with other changes. Run it through
   * [ModPlanExecutor] to get the refactoring events and one global undo step. This is the integration point for a refactoring that
   * a quick fix or an action returns.
   */
  val command: ModCommand = ModCompositeCommand(writes + listOfNotNull(navigation))

  private val snapshots: Map<VirtualFile, FileSnapshot> = snapshotsOf(writes)

  /**
   * The files that the execution keeps as the analysis saw them, see [isUnchanged]: every moved or deleted file, everything inside a
   * moved or deleted directory, and every existing directory that a file is created or moved into.
   */
  internal val snapshotFiles: Set<VirtualFile>
    get() = snapshots.keys

  /**
   * The files that must be writable for the execution: the files that it writes, the files inside a moved or deleted directory, and the
   * directories that a created, moved or deleted file leaves or enters. [ModPlanExecutor] writes nothing if one of them is read-only, so
   * an interactive client asks the user to make them writable before.
   */
  val writtenFilesAndDirectories: List<VirtualFile>
    get() {
      val files = LinkedHashSet(affectedFiles)
      files.addAll(snapshotFiles)
      for (write in writes) {
        when (write) {
          is ModCreateFile -> files.add(existingAncestor(write.file().parent))
          is ModMoveFile -> {
            files.add(existingAncestor(write.targetFile().parent))
            write.file().parent?.let { files.add(it) }
          }
          is ModDeleteFile -> write.file().parent?.let { files.add(it) }
          else -> Unit
        }
      }
      return files.toList()
    }

  /**
   * Whether [file] is as the analysis saw it: at the same path, with the same stamp, and for a directory with the same children. The
   * stamp does not change when a file is renamed or a directory gets a new child. A directory that a file is created or moved into is
   * only at the same path. A file that the execution does not keep is unchanged.
   */
  internal fun isUnchanged(file: VirtualFile): Boolean {
    val snapshot = snapshots[file] ?: return true
    if (!file.isValid || file.path != snapshot.path) return false
    if (snapshot.children != null) return file.children.toSet() == snapshot.children
    return snapshot.stamp == null || stampOf(file) == snapshot.stamp
  }

  /**
   * A file as the analysis saw it.
   *
   * @param withContent whether the stamp and the children are kept too; else only the path
   */
  private class FileSnapshot(file: VirtualFile, withContent: Boolean) {
    val path: String = file.path
    /** The stamp; null if only the path is kept. */
    val stamp: Long? = if (withContent) stampOf(file) else null
    /** The children of a directory; null for a file, and if only the path is kept. */
    val children: Set<VirtualFile>? = if (withContent && file.isDirectory) file.children.toSet() else null
  }

  companion object {
    /** The snapshots of [snapshotFiles]: the moved and deleted files first, in the order of [writes], then the destinations. */
    private fun snapshotsOf(writes: List<ModCommand>): Map<VirtualFile, FileSnapshot> {
      val snapshots = LinkedHashMap<VirtualFile, FileSnapshot>()
      for (write in writes) {
        if (write is ModDeleteFile || write is ModMoveFile) {
          VfsUtilCore.visitChildrenRecursively(writtenFile(write), object : VirtualFileVisitor<Unit>(NO_FOLLOW_SYMLINKS) {
            override fun visitFile(file: VirtualFile): Boolean = snapshots.putIfAbsent(file, FileSnapshot(file, true)) == null
          })
        }
      }
      for (write in writes) {
        val destination = when (write) {
          is ModCreateFile -> write.file().parent
          is ModMoveFile -> write.targetFile().parent
          else -> continue
        }
        val existingDestination = existingAncestor(destination)
        snapshots.putIfAbsent(existingDestination, FileSnapshot(existingDestination, false))
      }
      return snapshots
    }

    /** The path of [file], also of a file that does not exist yet. */
    internal fun pathOf(file: VirtualFile): String {
      return if (file is FutureVirtualFile) {
        pathOf(file.parent) + "/" + file.name
      }
      else {
        file.path
      }
    }

    /**
     * The stamp of the document of [file], which also moves with the unsaved edits; of the file if it has no document, as a directory.
     * A document that nobody loaded has the stamp of the file, so this does not load one.
     */
    private fun stampOf(file: VirtualFile): Long =
      FileDocumentManager.getInstance().getCachedDocument(file)?.modificationStamp ?: file.modificationStamp

    /** [file], or the first of its parents that exists, if [file] does not exist yet. */
    internal fun existingAncestor(file: VirtualFile): VirtualFile {
      var result = file
      while (result is FutureVirtualFile) {
        result = result.parent
      }
      return result
    }

    internal fun writtenFile(write: ModCommand): VirtualFile {
      return when (write) {
        is ModCreateFile -> write.file()
        is ModUpdateFileText -> write.file()
        is ModMoveFile -> write.file()
        is ModDeleteFile -> write.file()
        else -> throw IllegalArgumentException("Not a file write: $write")
      }
    }
  }
}

/**
 * What the provider of a language, such as the Java safe delete provider, found for one subject of a ModPlan refactoring. The engine
 * turns the results of all the subjects into one plan.
 */
sealed interface ModPlanAnalysisResult {
  /**
   * The edits and the conflicts that the provider found for one subject.
   *
   * @property edits the changes
   * @property conflicts the conflicts of the refactoring, and the non-code usages: the places that are not edited
   */
  @JvmRecord
  data class Found(val edits: @JvmSuppressWildcards List<ModPlanEdit>, val conflicts: ModPlanConflicts) : ModPlanAnalysisResult

  /**
   * The refactoring cannot run for the subject.
   *
   * @property reason the cause; never [RefusedReason.EDIT_FAILED]: only the engine sets it
   */
  @JvmRecord
  data class Refused(val reason: RefusedReason) : ModPlanAnalysisResult {
    init {
      require(reason != RefusedReason.EDIT_FAILED) { "Only the engine refuses with $reason" }
    }
  }

  /** Why a ModPlan refactoring cannot run. */
  enum class RefusedReason {
    /** The refactoring cannot be applied to the element. */
    NOT_APPLICABLE,

    /** The language of the element did not opt in to the ModPlan refactoring. */
    NOT_SUPPORTED,

    /** An edit could not be turned into a command. */
    EDIT_FAILED,
  }
}
