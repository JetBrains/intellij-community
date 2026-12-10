// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan.copy

import com.intellij.codeInspection.options.OptMultiSelector
import com.intellij.codeInspection.options.OptPane
import com.intellij.codeInspection.util.IntentionName
import com.intellij.ide.scratch.ScratchUtil
import com.intellij.modcommand.FutureVirtualFile
import com.intellij.model.SymbolPointer
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.PsiCompiledElement
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.SmartPointerManager
import com.intellij.refactoring.RefactoringBundle
import com.intellij.refactoring.copy.CopyFilesOrDirectoriesHandler
import com.intellij.refactoring.modplan.ModPlan
import com.intellij.refactoring.modplan.ModPlanAnalysisResult
import com.intellij.refactoring.modplan.ModPlanChain
import com.intellij.refactoring.modplan.ModPlanChainBuilder
import com.intellij.refactoring.modplan.ModPlanConflicts
import com.intellij.refactoring.modplan.ModPlanEdit
import com.intellij.refactoring.modplan.ModPlanFinalStep
import com.intellij.refactoring.modplan.ModPlanOption
import com.intellij.refactoring.modplan.ModPlanQuestion
import com.intellij.refactoring.modplan.ModPlanRefactoring
import com.intellij.refactoring.modplan.ModPlanRequest
import com.intellij.refactoring.modplan.copy.ModPlanCopyProvider.Copy
import com.intellij.refactoring.modplan.copy.ModPlanCopyProvider.Target
import com.intellij.refactoring.modplan.copy.impl.ModPlanCopyFilesQuestion
import com.intellij.refactoring.modplan.copy.impl.ModPlanGenericCopyProvider
import com.intellij.refactoring.move.moveFilesOrDirectories.MoveFilesOrDirectoriesUtil
import com.intellij.util.IncorrectOperationException
import com.intellij.util.concurrency.annotations.RequiresReadLock

/**
 * The copy of files, directories, classes and declarations on the ModPlan engine. [chain] asks for the target, then which existing target
 * files are overwritten or appended to, then joins the analyses of the providers into one plan: the directories that the copy creates, then the copies.
 * A provider copies the files of its language, see [ModPlanCopyProvider]; a file that no provider owns is copied as it is.
 * Unlike the legacy copy, which publishes no refactoring event, the write publishes the start and the end of the refactoring with no
 * data; no refactoring element listener hears about the copy, as in the legacy copy.
 *
 * For example, the copy of the directory `source` with `a.txt` and an empty `empty` into `target/deep`, which does not exist:
 * ```
 * target/deep               -> created, with its parent `target`
 * target/deep/source        -> created
 * target/deep/source/a.txt  -> a copy of the text
 * target/deep/source/empty  -> created, as an empty directory is copied too
 * ```
 */
@Service(Service.Level.APP)
class ModPlanCopyRefactoring : ModPlanRefactoring {
  override fun id(): String = REFACTORING_ID

  override fun title(): @IntentionName String = RefactoringBundle.message("copy.files.copy.title")

  /**
   * No owner of a file of the copy is legacy only for it, also in a copied directory. The file of a copied class or declaration is checked
   * too. Unlike the default, a class of a library is supported if it has sources: the copy reads them and writes only the target. In dumb
   * mode, the owner of each file is [DumbAware], as the legacy copy needs a dumb-aware copy handler.
   */
  override fun isSupported(request: ModPlanRequest): Boolean {
    val dumbService = DumbService.getInstance(request.project())
    return request.subjects().all { subject ->
      when (val element = subject.element()?.let { getCopiedOriginal(it) }) {
        null, is PsiCompiledElement -> false
        is PsiFileSystemItem -> findCopiedFiles(element)?.all { file -> canOwnerCopy(file, dumbService) } == true
        else -> element.containingFile?.let { file -> canOwnerCopy(file, dumbService) } == true
      }
    }
  }

  /**
   * Whether the copy of [request] writes a file as bytes, with [ModPlanEdit.CreateBinary], which LSP cannot apply: a binary file, or a
   * file of the generic copy whose text would lose its BOM or its encoding. For example, a directory with `icon.png` or with a file with a
   * BOM has such a copy, a directory of `.java` and `.txt` files in the default encoding has not.
   */
  @RequiresReadLock
  fun hasBinaryCopies(request: ModPlanRequest): Boolean {
    return request.subjects().any { subject ->
      val element = subject.element()?.let { getCopiedOriginal(it) } as? PsiFileSystemItem ?: return@any false
      findCopiedFiles(element).orEmpty().any { file ->
        getOwnerProvider(file) == ModPlanGenericCopyProvider && ModPlanGenericCopyProvider.isBinaryCopy(file)
      }
    }
  }

  private fun canOwnerCopy(file: PsiFile, dumbService: DumbService): Boolean {
    val owner = getOwnerProvider(file)
    return dumbService.isUsableInCurrentContext(owner) && !owner.isLegacyOnly(file)
  }

  override fun chain(chainBuilder: ModPlanChainBuilder): ModPlanChain<ModPlanFinalStep<ModPlan>> {
    val elements = findCopiedOriginals(chainBuilder.request) ?: return refuseCopy(chainBuilder, null, null)
    val targetChain = findRequestOwner(elements)?.prepareRequest(chainBuilder) ?: askTarget(chainBuilder)
    return targetChain.andThen { afterTarget, target -> askExistingFiles(afterTarget, target) }
  }

  /**
   * Plans the copies once, with the target, then asks which existing target files are overwritten or appended to and goes on with the
   * analyses.
   */
  private fun askExistingFiles(chainBuilder: ModPlanChainBuilder, target: Target?): ModPlanChain<ModPlanFinalStep<ModPlan>> {
    val elements = findCopiedOriginals(chainBuilder.request) ?: return refuseCopy(chainBuilder, null, null)
    val targetDirectory = target?.let { findTargetDirectory(it.directoryUrl) } ?: return refuseCopy(chainBuilder, elements.first(), null)
    // A directory is not copied into itself or into its own subdirectory, as in the legacy copy. The target may not exist yet,
    // so its nearest existing parent is checked.
    //   `source` into `source/inner`, which does not exist  -> refused: "Cannot place directory into itself."
    //   `source` into the existing `source/inner`           -> refused: "Cannot place directory into its subdirectory."
    val existingTarget = elements.first().manager.findDirectory(getNearestExistingDirectory(targetDirectory))
    for (directory in elements.filterIsInstance<PsiDirectory>()) {
      try {
        MoveFilesOrDirectoriesUtil.checkIfMoveIntoSelf(directory, existingTarget)
      }
      catch (e: IncorrectOperationException) {
        return refuseCopy(chainBuilder, directory, e.message)
      }
    }
    val createdDirectories = ArrayList<FutureVirtualFile>(collectCreatedDirectories(targetDirectory))
    // A new name applies to the only subject. With several subjects it is ignored.
    //   [source], new file name c.txt        -> the only file of `source` is copied as c.txt
    //   [a.txt, b.txt], new file name c.txt  -> both keep their names
    val newDirectoryName = target.newDirectoryName.takeIf { !it.isNullOrEmpty() && elements.size == 1 }
    val newFileName = target.newFileName.takeIf { !it.isNullOrEmpty() && elements.size == 1 }
    val copies = ArrayList<Copy>()
    for (element in elements.filterIsInstance<PsiFileSystemItem>()) {
      when (element) {
        is PsiDirectory -> {
          val newNameOfOnlyFile = newFileName.takeIf { findCopiedFiles(element)?.size == 1 }
          collectDirectoryCopies(element, targetDirectory, newDirectoryName ?: element.name, newNameOfOnlyFile, copies, createdDirectories)
        }
        is PsiFile -> copies.add(createWholeFileCopy(element, targetDirectory, newFileName))
      }
    }
    // The copied classes or declarations of one file make one copy of that file.
    //   Foo and Bar, both in Foo.java  -> one copy of Foo.java with the two classes
    val declarationsByFile = elements.filter { it !is PsiFileSystemItem }.groupBy { it.containingFile }
    for ([file, declarations] in declarationsByFile) {
      copies.add(createOwnedFileCopy(file, declarations, targetDirectory, newFileName))
    }
    // Of several copies onto one file, the last one wins, as the legacy copy overwrites the earlier copy with the default answer of its
    // question about an existing file:
    //   a/x.txt and b/x.txt copied into target  -> target/x.txt gets the text of b/x.txt
    val copiesByTarget = copies.associateBy { it.target.path }.values.toList()
    // A copy of a file onto itself is refused, as in the legacy copy.
    //   source/a.txt copied into `source`  -> refused: the file already exists in the directory
    copiesByTarget.firstOrNull { it.target == it.original.virtualFile }?.let { copy ->
      val message = RefactoringBundle.message("dialog.message.file.already.exists.in.directory", copy.target.name,
                                              copy.target.parent.presentableUrl)
      return refuseCopy(chainBuilder, copy.original.element, message)
    }
    val layout = CopyLayout(copiesByTarget, createdDirectories)
    val copiesOntoExistingFiles = copiesByTarget.filter { it.target !is FutureVirtualFile }
    val appendableFiles = copiesOntoExistingFiles.filter { getOwnerProvider(it).canAppendTo(it) }.map { it.target }
    val question = findExistingFilesQuestion(copiesOntoExistingFiles.map { it.target }, appendableFiles)
    return chainBuilder.ask(question) { answered -> analyzeChosenCopies(answered, layout) }
  }

  /**
   * Joins the qualified names of the copies, then runs the analysis of each copy, one after another.
   *
   * For example, `a.txt` of one provider and `b.txt` of another are copied from `x` to `y`. Both providers get the same map
   * `{x.a.txt -> y.a.txt, x.b.txt -> y.b.txt}`, so a reference from one copy to the other can point at the copy.
   */
  private fun analyzeChosenCopies(chainBuilder: ModPlanChainBuilder, layout: CopyLayout): ModPlanChain<ModPlanFinalStep<ModPlan>> {
    val copies = findChosenCopies(layout, chainBuilder.request)
    val newQualifiedNames = copies.flatMap { copy -> getOwnerProvider(copy).getCopiedQualifiedNames(copy).entries }
      .associate { it.key to it.value }
    return analyzeAll(chainBuilder, copies, newQualifiedNames, emptyList(), layout)
  }

  /** Runs the analysis of each copy, then ends with the step that creates the plan. */
  private fun analyzeAll(
    chainBuilder: ModPlanChainBuilder,
    remainingCopies: List<Copy>,
    newQualifiedNames: Map<String, String>,
    analysisSteps: List<ModPlanFinalStep<ModPlanAnalysisResult>>,
    layout: CopyLayout,
  ): ModPlanChain<ModPlanFinalStep<ModPlan>> {
    val copy = remainingCopies.firstOrNull() ?: return chainBuilder.finish { request -> buildCopyPlan(request, layout, analysisSteps) }
    return getOwnerProvider(copy).analyze(chainBuilder, copy, newQualifiedNames).andThen { afterAnalysis, analysisStep ->
      analyzeAll(afterAnalysis, remainingCopies.drop(1), newQualifiedNames, analysisSteps + analysisStep, layout)
    }
  }

  /**
   * The plan: the directories that the copy creates, the edits of the analyses, then the opening of the first copy.
   *
   * For example, the copy of `source/a.txt` into the new directory `target/second`, with [ModPlanCopyOptions.OPEN_IN_EDITOR] on:
   * ```
   * CreateDirectory  target/second
   * Create           target/second/a.txt
   * Navigate         target/second/a.txt
   * ```
   */
  private fun buildCopyPlan(
    request: ModPlanRequest,
    layout: CopyLayout,
    analysisSteps: List<ModPlanFinalStep<ModPlanAnalysisResult>>,
  ): ModPlan {
    // The copy of an empty directory has no copies of files, only the created directories.
    val anchor = layout.copies.firstOrNull()?.original?.element ?: findCopiedOriginals(request)?.firstOrNull()
                 ?: return ModPlan.RefusedPlan(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, null as PsiElement?, null)
    val foundAnalyses = analysisSteps.map { analysisStep ->
      when (val analysis = analysisStep.run(request)) {
        is ModPlanAnalysisResult.Refused -> return ModPlan.RefusedPlan(analysis.reason, anchor, null)
        is ModPlanAnalysisResult.Found -> analysis
      }
    }
    val firstCopy = findChosenCopies(layout, request).firstOrNull()
    val navigation = if (firstCopy != null && request.optionValues().get(ModPlanCopyOptions.OPEN_IN_EDITOR)) {
      // The copy of the bytes deletes the overwritten file and creates it again, so the navigation finds the file by its name.
      val target = firstCopy.target
      listOf(ModPlanEdit.Navigate(target as? FutureVirtualFile ?: FutureVirtualFile(target.parent, target.name, target.fileType)))
    }
    else {
      emptyList()
    }
    val edits = buildList {
      layout.createdDirectories.mapTo(this) { ModPlanEdit.CreateDirectory(it) }
      foundAnalyses.flatMapTo(this) { it.edits }
      addAll(navigation)
    }
    val conflicts = foundAnalyses.fold(ModPlanConflicts.EMPTY) { mergedConflicts, analysis -> mergedConflicts.merge(analysis.conflicts) }
    return ModPlan.createPlan(edits, conflicts, RefactoringBundle.message("command.name.copy"), REFACTORING_ID, anchor,
                              trashDeletedFiles = false)
  }

  /**
   * What the chain keeps after the target: it holds no live PSI.
   *
   * @property copies the copies, before the answer about the existing files
   * @property createdDirectories the directories that the copy creates, each after its parent
   */
  private class CopyLayout(val copies: List<Copy>, val createdDirectories: List<FutureVirtualFile>)

  /**
   * Plans the copy of a file that a provider owns, or of its [declarations]. [newName] names the only declaration or the only class of the
   * file, and the copy, with the extension of [file]: `Bar` and `Bar.java` both give `Bar.java` and the class `Bar`.
   *
   * For example, `p1/Foo.java` is copied:
   * ```
   * new name Bar       -> file Bar.java, class Bar
   * new name Bar.java  -> file Bar.java, class Bar
   * new name b.txt     -> file b.txt, no new class name: the name has a dot, but not the extension of the file
   * no new name        -> file Foo.java, the class keeps its name
   * ```
   * The directory `p1` with only `Foo.java` is copied into `p2` with the new name `Bar` in the same way: the copy is `p2/p1/Bar.java` with
   * `package p2.p1;` and `public class Bar {}`.
   */
  private fun createOwnedFileCopy(file: PsiFile, declarations: List<PsiElement>, targetDirectory: VirtualFile, newName: String?): Copy {
    if (newName == null) return createCopyInDirectory(file, declarations, targetDirectory, file.name, null)
    val extension = file.name.substringAfterLast('.', "")
    // Only a name with no dot left names a class.
    val declarationName = newName.removeSuffix(".$extension").takeIf { !it.contains('.') }
    val targetName = if (newName.contains('.') || extension.isEmpty()) {
      newName
    }
    else {
      "$newName.$extension"
    }
    return createCopyInDirectory(file, declarations, targetDirectory, targetName, declarationName)
  }

  /** Plans the copy of the whole [file] into [targetDirectory]: a file that no provider owns keeps its text, so [newName] names only it. */
  private fun createWholeFileCopy(file: PsiFile, targetDirectory: VirtualFile, newName: String?): Copy {
    if (getOwnerProvider(file) === ModPlanGenericCopyProvider) {
      return createCopyInDirectory(file, emptyList(), targetDirectory, newName ?: file.name, null)
    }
    return createOwnedFileCopy(file, emptyList(), targetDirectory, newName)
  }

  /** The copy of [file] named [targetName] in [targetDirectory]: the file that is there already, else a file that the copy creates. */
  private fun createCopyInDirectory(
    file: PsiFile,
    declarations: List<PsiElement>,
    targetDirectory: VirtualFile,
    targetName: String,
    newName: String?,
  ): Copy {
    val target = (if (targetDirectory is FutureVirtualFile) null else targetDirectory.findChild(targetName))
                 ?: FutureVirtualFile(targetDirectory, targetName, FileTypeManager.getInstance().getFileTypeByFileName(targetName))
    return Copy(SmartPointerManager.createPointer(file), declarations.map { SymbolPointer.of(it) }, target, newName, false)
  }

  /**
   * Plans the copy of [directory] into [parent] under [name], with its files and its subdirectories, also the empty ones.
   * [newFileName] names the only file of the directory, as the legacy copy of classes does: `Bar` names the file and its class.
   *
   * For example, `source` with `a.txt` and `nested/b.txt` goes into `target`: `target/source/a.txt` and `target/source/nested/b.txt`.
   * A directory that exists in the target is not created again; a missing one is added to [createdDirectories], parents first.
   */
  private fun collectDirectoryCopies(
    directory: PsiDirectory,
    parent: VirtualFile,
    name: String,
    newFileName: String?,
    copies: MutableList<Copy>,
    createdDirectories: MutableList<FutureVirtualFile>,
  ) {
    val existingDirectory = if (parent is FutureVirtualFile) null else parent.findChild(name)?.takeIf { it.isDirectory }
    val targetDirectory = existingDirectory ?: FutureVirtualFile(parent, name, null).also { createdDirectories.add(it) }
    for (file in directory.files) {
      copies.add(createWholeFileCopy(file, targetDirectory, newFileName))
    }
    for (subdirectory in directory.subdirectories) {
      collectDirectoryCopies(subdirectory, targetDirectory, subdirectory.name, newFileName, copies, createdDirectories)
    }
  }

  /**
   * The question which of [existingFiles] are overwritten; with [appendableFiles], also which of them are appended to, in a list of each
   * option, as the legacy copy of Kotlin declarations asks "Append", "Overwrite" or "Cancel". A file that is chosen in no list is skipped.
   *
   * For example, `target/a.txt` and `target/b.txt` exist, and the owner of `a.txt` can append:
   * ```
   * list "Append"     -> [target/a.txt]
   * list "Overwrite"  -> [target/a.txt, target/b.txt]
   * ```
   * With no appendable file, the form has only the list of the overwrite. If no target file exists, there is no question.
   */
  private fun findExistingFilesQuestion(existingFiles: List<VirtualFile>, appendableFiles: List<VirtualFile>): ModPlanQuestion? {
    if (existingFiles.isEmpty()) return null
    if (appendableFiles.isEmpty()) {
      val overwrittenFilesSelector = createFilesSelector(ModPlanCopyOptions.OVERWRITTEN_FILES,
                                                         RefactoringBundle.message("copy.existing.files.overwrite.group"), existingFiles)
      return ModPlanQuestion.Form(OptPane.pane(overwrittenFilesSelector), listOf(ModPlanCopyOptions.OVERWRITTEN_FILES), null)
    }
    val pane = OptPane.pane(
      createFilesSelector(ModPlanCopyOptions.APPENDED_FILES, ModPlanCopyOptions.APPENDED_FILES.description.get(), appendableFiles),
      createFilesSelector(ModPlanCopyOptions.OVERWRITTEN_FILES, ModPlanCopyOptions.OVERWRITTEN_FILES.description.get(), existingFiles),
    )
    return ModPlanQuestion.Form(pane, listOf(ModPlanCopyOptions.APPENDED_FILES, ModPlanCopyOptions.OVERWRITTEN_FILES), null)
  }

  private fun createFilesSelector(option: ModPlanOption<String>,
                                  label: @NlsContexts.Label String,
                                  files: List<VirtualFile>): OptMultiSelector {
    val choices = files.map { ModPlanQuestion.Choice(it.path, it.presentableUrl, null) }
    return OptPane.multiSelector(option.id, label, choices, OptMultiSelector.SelectionMode.MULTIPLE_OR_EMPTY)
  }

  companion object {
    private const val REFACTORING_ID = "refactoring.copyClass"

    @JvmStatic
    fun getInstance(): ModPlanCopyRefactoring = service()

    /**
     * The question of the subjects as they are, files and directories, if the owner of the request asks no question of its own. It starts
     * in [ModPlanCopyOptions.INITIAL_DIRECTORY], else in the common parent directory of the subjects, as the legacy copy of files does.
     *
     * @return the chain that ends with the target: the directory of [ModPlanCopyOptions.findAnsweredDirectoryUrl], and
     * [ModPlanCopyOptions.NEW_NAME]: the new name of the only directory, else of the only file; null if a subject is gone
     */
    @JvmStatic
    fun askTarget(chainBuilder: ModPlanChainBuilder): ModPlanChain<Target?> {
      val request = chainBuilder.request
      val elements = findCopiedOriginals(request) ?: return chainBuilder.passValue(null)
      val items = elements.map { element -> element as? PsiFileSystemItem ?: element.containingFile }.distinct()
      val initialDirectoryUrl = request.optionValues().get(ModPlanCopyOptions.INITIAL_DIRECTORY).ifEmpty {
        val commonParent = CopyFilesOrDirectoriesHandler.getCommonParentDirectory(items.toTypedArray())?.virtualFile
        commonParent?.takeIf { !ScratchUtil.isScratch(it) }?.url.orEmpty()
      }
      val question = ModPlanCopyFilesQuestion(items.map { SymbolPointer.of(it) }, initialDirectoryUrl)
      val isOnlyDirectory = items.singleOrNull() is PsiDirectory
      return chainBuilder.ask(question) { answered ->
        val optionValues = answered.request.optionValues()
        val newName = optionValues.get(ModPlanCopyOptions.NEW_NAME).takeIf { it.isNotEmpty() }
        val directoryUrl = ModPlanCopyOptions.findAnsweredDirectoryUrl(request.project(), optionValues)
                           ?: return@ask answered.passValue(null)
        answered.passValue(if (isOnlyDirectory) Target(directoryUrl, newName, null) else Target(directoryUrl, null, newName))
      }
    }

    /**
     * For example, `source` with `a.txt` and `B.java` is copied, and a Java provider owns `.java` files: it owns `B.java`, so it is the
     * owner of the request and decides the target. If no provider owns a file, the result is null and [askTarget] asks.
     *
     * @return the first provider that owns a file of [elements], also a file of a directory, as the legacy copy takes the first handler
     * that can copy them; null if no provider owns one
     */
    private fun findRequestOwner(elements: List<PsiElement>): ModPlanCopyProvider? {
      val files = elements.flatMap { element ->
        if (element is PsiFileSystemItem) findCopiedFiles(element).orEmpty() else listOfNotNull(element.containingFile)
      }.filter { !it.fileType.isBinary }
      return ModPlanCopyProvider.EP_NAME.findFirstSafe { provider -> files.any { provider.isOwner(it) } }
    }

    /**
     * For example, two providers own `a.txt`: the first in the extension order copies it. `image.png` goes to the generic provider,
     * also if a provider owns every file.
     *
     * @return the first provider that owns [file]; the generic provider if there is none, or if the file is binary, such as a compiled
     * class, whose PSI a language provider could take for its source
     */
    private fun getOwnerProvider(file: PsiFile): ModPlanCopyProvider {
      if (file.fileType.isBinary) return ModPlanGenericCopyProvider
      return ModPlanCopyProvider.EP_NAME.findFirstSafe { it.isOwner(file) } ?: ModPlanGenericCopyProvider
    }

    private fun getOwnerProvider(copy: Copy): ModPlanCopyProvider =
      copy.original.element?.let { getOwnerProvider(it) } ?: ModPlanGenericCopyProvider

    /**
     * For example, `a1.txt`, `a2.txt` and `a3.txt` are copied onto existing files, their owner can append, and the user chose
     * `target/a1.txt` for the append, and `target/a1.txt` and `target/a2.txt` for the overwrite:
     * ```
     * a1.txt  -> appended, the append wins over the overwrite
     * a2.txt  -> overwritten
     * a3.txt  -> skipped, chosen for neither
     * ```
     * A copy onto a file that does not exist yet is always made.
     *
     * @return the copies that are made: a copy onto an existing file is appended to it if the user chose its path for the append and its
     * owner can append, else overwrites it if the user chose its path for the overwrite, else is skipped
     */
    private fun findChosenCopies(layout: CopyLayout, request: ModPlanRequest): List<Copy> {
      val appendedPaths = request.optionValues().chosenKeys(ModPlanCopyOptions.APPENDED_FILES)
      val overwrittenPaths = request.optionValues().chosenKeys(ModPlanCopyOptions.OVERWRITTEN_FILES)
      return layout.copies.mapNotNull { copy ->
        when {
          copy.target is FutureVirtualFile -> copy
          copy.target.path in appendedPaths && getOwnerProvider(copy).canAppendTo(copy) -> {
            Copy(copy.original, copy.declarations, copy.target, copy.newName, true)
          }
          copy.target.path in overwrittenPaths -> copy
          else -> null
        }
      }
    }

    /** @return what the copy of [subject] copies: a class of a library is copied from its source, as in the legacy copy */
    private fun getCopiedOriginal(subject: PsiElement): PsiElement = subject as? PsiFileSystemItem ?: subject.navigationElement

    /** @return what the copy of the subjects of [request] copies; null if a subject is gone */
    private fun findCopiedOriginals(request: ModPlanRequest): List<PsiElement>? =
      request.subjects().map { subject -> subject.element()?.let { getCopiedOriginal(it) } ?: return null }

    /** @return the files of [item], also in its subdirectories; null if the PSI of one of them is gone */
    private fun findCopiedFiles(item: PsiFileSystemItem): List<PsiFile>? {
      val virtualFiles = ArrayList<VirtualFile>()
      VfsUtilCore.iterateChildrenRecursively(item.virtualFile ?: return null, null) { file ->
        if (!file.isDirectory) virtualFiles.add(file)
        true
      }
      return virtualFiles.map { item.manager.findFile(it) ?: return null }
    }

    /**
     * For example, `/p/src` exists and `/p/src/a` does not: the URL of `/p/src/a/b` gives a [FutureVirtualFile] `b` in a
     * [FutureVirtualFile] `a` in `src`. The target `target/deep` of a project with no `target` gives `deep` in `target`.
     *
     * @return the directory of [url]; a [FutureVirtualFile] under the nearest existing directory if it does not exist; null if none
     */
    private fun findTargetDirectory(url: String): VirtualFile? {
      if (url.isEmpty()) return null
      val existingFile = VirtualFileManager.getInstance().findFileByUrl(url)
      if (existingFile != null) return existingFile.takeIf { it.isDirectory }
      val separator = url.lastIndexOf('/')
      if (separator <= url.indexOf("://") + 3) return null
      val parent = findTargetDirectory(url.substring(0, separator)) ?: return null
      return FutureVirtualFile(parent, url.substring(separator + 1), null)
    }

    private fun getNearestExistingDirectory(directory: VirtualFile): VirtualFile =
      if (directory is FutureVirtualFile) getNearestExistingDirectory(directory.parent) else directory

    /** @return the directories from the first one that does not exist to [directory] */
    private fun collectCreatedDirectories(directory: VirtualFile): List<FutureVirtualFile> =
      if (directory is FutureVirtualFile) collectCreatedDirectories(directory.parent) + directory else emptyList()

    private fun refuseCopy(
      chainBuilder: ModPlanChainBuilder,
      element: PsiElement?,
      message: String?,
    ): ModPlanChain<ModPlanFinalStep<ModPlan>> {
      val refusedPlan = ModPlan.RefusedPlan(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, element, message)
      return chainBuilder.finish { refusedPlan }
    }
  }
}
