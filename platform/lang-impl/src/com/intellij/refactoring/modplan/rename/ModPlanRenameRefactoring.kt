// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan.rename

import com.intellij.lang.findUsages.DescriptiveNameUtil
import com.intellij.model.SymbolPointer
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.pom.PomTargetPsiElement
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiNameIdentifierOwner
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.SmartPsiFileRange
import com.intellij.psi.impl.RenameableFakePsiElement
import com.intellij.psi.search.SearchScope
import com.intellij.refactoring.RefactoringBundle
import com.intellij.refactoring.listeners.RefactoringEventData
import com.intellij.refactoring.modplan.ModPlan
import com.intellij.refactoring.modplan.ModPlanAnalysisResult
import com.intellij.refactoring.modplan.ModPlanAnalysisResult.RefusedReason
import com.intellij.refactoring.modplan.ModPlanChain
import com.intellij.refactoring.modplan.ModPlanChainBuilder
import com.intellij.refactoring.modplan.ModPlanCommandInterpreter
import com.intellij.refactoring.modplan.ModPlanConflicts
import com.intellij.refactoring.modplan.ModPlanEdit
import com.intellij.refactoring.modplan.ModPlanFinalStep
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.ModPlanRefactoring
import com.intellij.refactoring.modplan.ModPlanRenameableElement
import com.intellij.refactoring.modplan.ModPlanRequest
import com.intellij.refactoring.modplan.rename.ModPlanRenameProvider.ElementsForRename
import com.intellij.refactoring.rename.PsiElementRenameHandler
import com.intellij.refactoring.rename.RenameProcessor
import com.intellij.refactoring.rename.UnresolvableCollisionUsageInfo
import com.intellij.usageView.UsageInfo
import com.intellij.usageView.UsageViewBundle
import com.intellij.usageView.UsageViewUtil
import com.intellij.util.IncorrectOperationException
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.concurrency.annotations.RequiresReadLock
import org.jetbrains.annotations.ApiStatus
import java.util.Optional
import java.util.function.Supplier

private typealias RenameChain = ModPlanChain<ModPlanFinalStep<ModPlan>>

/**
 * The rename on the ModPlan engine: the new name is an option of the request, see [request]. The [chain] of one request runs in the
 * order of the legacy rename, with a dialog or inline:
 * - for the requested subject: [ModPlanRenameProvider.substituteRequest] of its owner, which can replace it, such as by the base method
 *   of an override. Then the engine asks the options of the rename for the target, kept in the
 *   [storage][ModPlanRenameProvider.searchStorage] of the owner of the target. Then [ModPlanRenameProvider.prepare] of every provider adds
 *   what it renames with the target. If the target already has the new name, the chain ends with an accepted plan with no write. Then no
 *   refusal, no preparation, no related rename and no search runs;
 * - the related renames: if a renamer factory is on and applicable to a subject, the search of the subject runs first. The
 *   renamers of the subject get its usages. A question for each renamer that has something
 *   to rename. Then the search of every element that the chosen ones add. An element with an unresolvable collision keeps its name. Then
 *   [ModPlanRenameProvider.prepare] of every provider for every element that stays;
 * - the search: [ModPlanRenameProvider.findUsages] of the owner for every subject that has no usages yet. It runs after the last
 *   question, as a plain search with no question. If no renamer adds an element, each subject is searched once;
 * - the final step: [ModPlanRenameProvider.analyze] of every subject, then the plan, whose usages are the places of the usages. The
 *   analysis of the target also gives the conflicts of the new names.
 *
 * A question that is answered in the request is not asked, so a caller that asked with its own UI, such as the legacy rename dialog, puts
 * its answers in the options, and a headless caller is asked nothing. As in the legacy rename, what is renamed is computed once in a run; a
 * run that starts again computes it again. The request does not change: only what is renamed so far with the owners, [RenamedSubjects],
 * goes from one step to the next. The engine finds the owner of a subject once, when the subject joins the run.
 */
@Service(Service.Level.APP)
class ModPlanRenameRefactoring : ModPlanRefactoring {
  override fun id(): String = REFACTORING_ID

  override fun title(): String = RefactoringBundle.message("rename.title")

  override fun targetsNodeText(): String = UsageViewBundle.message("node.targets")

  override fun nonCodeUsagesHeader(nonCodeUsages: Int, files: Int): String {
    return RefactoringBundle.message("comments.elements.header", UsageViewBundle.getOccurencesString(nonCodeUsages, files))
  }

  /**
   * The subject is owned by a registered [ModPlanRenameProvider]; it searches nothing. In dumb mode, the owner is [DumbAware], as the
   * legacy rename needs a dumb-aware processor.
   */
  override fun isSupported(request: ModPlanRequest): Boolean {
    val dumbService = DumbService.getInstance(request.project())
    return super.isSupported(request) && request.subjects().all { subject ->
      findOwner(subject)?.let { owner -> dumbService.isUsableInCurrentContext(owner) } == true
    }
  }
  override fun chain(chainBuilder: ModPlanChainBuilder): RenameChain {
    val subject = chainBuilder.request.subjects().first()
    val newName = chainBuilder.request.optionValues().get(ModPlanRenameOptions.NEW_NAME)
    val element = subject.element() ?: return endChainWithRefusedPlan(chainBuilder, RefusedReason.NOT_APPLICABLE, subject)
    // The owner of the requested element.
    //   a Java method     -> the provider of the Java methods
    //   an element of Go  -> no owner, Go is not a supported language
    val owner = findOwner(subject)
    // The legacy rename action checks the veto of the element that the user picks, before the substitution. With no substitution, the
    // caller gives an element after it, as the legacy dialog and quick fix do.
    val substitutes = chainBuilder.request.optionValues().get(ModPlanRenameOptions.SUBSTITUTE_TARGET)
    if (substitutes && PsiElementRenameHandler.isVetoed(element) && !canRenameInline(element, owner)) {
      return endChainWithRefusedPlan(chainBuilder, RefusedReason.NOT_APPLICABLE, subject)
    }
    // With no owner the run is refused as not supported, and the interactive rename runs the legacy one.
    if (owner == null) {
      return endChainWithRefusedPlan(chainBuilder, RefusedReason.NOT_SUPPORTED, subject)
    }
    // The owner may replace the element, such as an override by its base method.
    // A null substitution refuses the run.
    //   Sub.run, the user chooses the base method  -> the target is Worker.run
    //   Sub.run, the user chooses only this one    -> the target is Sub.run
    //   the owner gives null                       -> refused, NOT_APPLICABLE
    return owner.substituteRequest(chainBuilder, subject).andThen { afterRequested, substitution ->
      if (substitution == null) {
        return@andThen endChainWithRefusedPlan(afterRequested, RefusedReason.NOT_APPLICABLE, subject)
      }
      val target = substitution.target
      val targetElement = target.element() ?: return@andThen endChainWithRefusedPlan(afterRequested, RefusedReason.NOT_APPLICABLE, subject)
      // The owner may rename an element of another provider instead, such as a base method in another language.
      val targetOwner = (if (target === subject) owner else findOwner(target))
                        ?: return@andThen endChainWithRefusedPlan(afterRequested, RefusedReason.NOT_SUPPORTED, subject)
      // The options of the rename are asked for the target, not for the requested element,
      // and the owner of the target keeps the answers. With no new name, the new name of the target is asked with the search options,
      // as the legacy rename dialog asks it after the substitution.
      //   target Worker.run          -> "search in comments", "search for text occurrences", the renamers
      //   target Worker.run, no name -> the same, and the new name of Worker.run first
      val nameInForm = afterRequested.request.optionValues().get(ModPlanRenameOptions.NAME_IN_FORM)
      val nameToAsk = when {
        newName.isNotEmpty() -> null
        nameInForm.isEmpty() -> (targetElement as? PsiNamedElement)?.name.orEmpty()
        else -> nameInForm
      }
      val questions = createRenameQuestions(targetElement, targetOwner.searchStorage(target), nameToAsk)
      afterRequested.askAll(questions) { afterQuestions ->
        // The caller gave the name, such as the inline rename after Enter or an LSP client. The name is the one of the requested element,
        // and the substitution turns it into the name of the target. With no name from the caller, the form asked the name of the target.
        //   getFirst renamed to getSecond, the target is the property first  -> second
        val targetName = if (newName.isNotEmpty()) {
          val subjectOldName = (subject.element() as? PsiNamedElement)?.name.orEmpty()
          substitution.targetNameComputer.computeTargetName(subject, target, newName, subjectOldName)
        }
        else {
          afterQuestions.request.optionValues().get(ModPlanRenameOptions.NEW_NAME)
        }
        renameTarget(afterQuestions, subject, target, targetName, targetOwner)
      }
    }
  }

  private fun renameTarget(
    afterQuestions: ModPlanChainBuilder,
    subject: SymbolPointer,
    target: SymbolPointer,
    targetName: String,
    targetOwner: ModPlanRenameProvider,
  ): RenameChain {
    // The target was checked before the questions, but PSI can change while the user answers.
    val targetElement = target.element() ?: return endChainWithRefusedPlan(afterQuestions, RefusedReason.NOT_APPLICABLE, subject)
    val optionValues = afterQuestions.request.optionValues()
    // The subjects of the request after the first one, each with its own option of the new name: newName1, newName2, ...
    //   subjects [a.txt, b.txt, c.txt], newName = x.txt, newName1 = y.txt, newName2 = z.txt
    //   -> b.txt becomes y.txt, c.txt becomes z.txt
    val additionalRenames = afterQuestions.request.subjects().drop(1).foldIndexed(ElementsForRename.EMPTY) { index, renames, additional ->
      renames.plus(additional, optionValues.get(ModPlanRenameOptions.createNewNameOption(index + 1)))
    }
    // Nothing to rename: the plan is accepted with no edit, and no check, no preparation and no search runs.
    //   Foo -> Foo, no additional rename  -> an accepted plan with no edit
    if (additionalRenames.subjects().isEmpty() && (targetElement as? PsiNamedElement)?.name == targetName) {
      return createUnchangedPlan(afterQuestions, target, targetName)
    }
    // The refusals that need no search go before the preparation and the searches:
    // an element out of the project, a read-only one, a wrong name.
    findRefusalOfTargetBeforeAnalysis(target, targetName)?.let { refusal ->
      return afterQuestions.finish { refusal }
    }
    val elements = ElementsForRename.of(target, targetName).plus(additionalRenames)
    val searches = ModPlanRenameSearches()
    // prepare, what every provider renames with the target.
    // the related renames, what the renamers add, with their questions.
    // the search of every subject and the plan.
    //   Worker.run -> execute
    //   prepare:          + Sub.run -> execute
    //   related renames:  + what the user chooses
    //   last step:            search and plan
    return prepareSubject(afterQuestions, target, RenamedSubjects.of(elements, target, targetOwner))
      .andThen { afterPrepare, prepared -> addRelatedRenames(afterPrepare, prepared, searches) }
      .andThen { afterRenamers, allSubjects -> searchAndCreatePlan(afterRenamers, allSubjects, searches) }
  }

  private fun createUnchangedPlan(
    afterRequested: ModPlanChainBuilder,
    target: SymbolPointer,
    targetName: String,
  ): ModPlanChain<ModPlanFinalStep<ModPlan>> {
    return afterRequested.finish { _ ->
      val element = target.element()
                    ?: return@finish ELEMENT_GONE_PLAN
      val commandName = RefactoringBundle.message("renaming.0.1.to.2", UsageViewUtil.getType(element),
                                                  DescriptiveNameUtil.getDescriptiveName(element), targetName)
      ModPlan.createPlan(emptyList(), ModPlanConflicts.EMPTY, commandName, REFACTORING_ID, element, false, emptyList(),
                         writeEventsForListeners(mapOf(element to targetName), emptyList()))
    }
  }

  /** @return the chain that ends with the plan that refuses the run at the place of [subject] */
  private fun endChainWithRefusedPlan(
    chainBuilder: ModPlanChainBuilder,
    reason: RefusedReason,
    subject: SymbolPointer,
  ): RenameChain {
    val refusal = ModPlan.RefusedPlan(reason, subject.element(), null)
    return chainBuilder.finish { refusal }
  }

  /**
   * Ends with the final step that searches every subject of [renamedSubjects] and creates the plan from the usages. The searches run in
   * the final step, after every question. A subject that is gone, read-only or has no owner refuses the run. The first subject is the
   * target. A subject of [searches] is not searched again: it gets the usages of its search.
   */
  private fun searchAndCreatePlan(chainBuilder: ModPlanChainBuilder, renamedSubjects: RenamedSubjects, searches: ModPlanRenameSearches): RenameChain {
    val elements = renamedSubjects.elements
    val subjects = elements.subjects()
    // No subject at all. A subject that is gone is found in the loop below.
    if (subjects.isEmpty()) {
      return chainBuilder.finish { ELEMENT_GONE_PLAN }
    }
    val owners = ArrayList<Pair<SymbolPointer, ModPlanRenameProvider>>()
    for (subject in subjects) {
      val element = subject.element()
      // An element that the rename adds can be one of a library, such as the base method of a method of the project.
      if (element == null || isInReadOnlyContainerForRename(element)) {
        return endChainWithRefusedPlan(chainBuilder, RefusedReason.NOT_APPLICABLE, subject)
      }
      // The owner was found when the subject joined the run. An element that a provider or a renamer added can have none.
      //   Sub.run, added by the preparation       -> the provider of the Java methods
      //   an added element that no provider owns  -> refused, NOT_SUPPORTED
      val owner = renamedSubjects.findOwner(subject) ?: return endChainWithRefusedPlan(chainBuilder, RefusedReason.NOT_SUPPORTED, subject)
      owners.add(subject to owner)
    }
    // The final step runs again with a new request when the user excludes a usage in the preview.
    return chainBuilder.finish { request -> createPlanFromUsages(request, elements, owners, searches) }
  }

  /**
   * The plan of the usages of the subjects of [owners], each with its owner; the first subject is the target. The places of the usages
   * are the usages of the plan, which the user may exclude in a preview. A place that two subjects found goes to the first one. A subject
   * whose edits are refused refuses the plan. The analysis of the target gives the conflicts of the new names, as in the legacy rename.
   *
   * [searches] gives the usages, so each subject is searched once in a run. The final step runs again for an exclusion, see
   * [ModPlanRefactoring.EXCLUDED_USAGES]. Then each owner gets the usages that are left, as the legacy rename gives `renameElement` the
   * usages that are left. With [ModPlanRenameOptions.SKIP_NON_PROJECT_USAGES] a usage in a file outside the content of the project is left
   * out as an excluded one.
   */
  private fun createPlanFromUsages(
    request: ModPlanRequest,
    elementsForRename: ElementsForRename,
    owners: List<Pair<SymbolPointer, ModPlanRenameProvider>>,
    searches: ModPlanRenameSearches,
  ): ModPlan {
    // No search runs here if the related renames searched the subject and PSI did not change since.
    //   Foo was searched for its renamers  -> its usages are taken, no search
    //   PSI changed since                  -> Foo is searched again
    val foundUsages = owners.map { [subject, owner] -> searches.findOrReuseUsages(subject, owner, elementsForRename, request) }
    // A subject that is gone refuses the run: PSI changed since the last check.
    val renamed = elementsForRename.elements()
                  ?: return ELEMENT_GONE_PLAN
    val skipNonProjectUsages = request.optionValues().get(ModPlanRenameOptions.SKIP_NON_PROJECT_USAGES)
    val projectFileIndex = ProjectFileIndex.getInstance(request.project())
    val placeKeysOfEarlierSubjects = HashSet<UsagePlaceKey>()
    val shownPlaceKeys = HashSet<UsagePlaceKey>()
    val usagePlaces = ArrayList<SmartPsiFileRange>()
    // What happens to one found usage, in this order:
    // 1. The preview shows no place for it: it is kept, and not shown. The final set of the renamed elements decides, see isShown: a
    //    usage at a renamed element has no place. A collision that cannot be resolved has none either, see findPlace.
    // 2. Its place belongs to an earlier subject: it is dropped. The two usages are one reference that two subjects found. The usages of
    //    one subject may share a place, such as a collision and a reference, so only an earlier subject counts. A resolvable collision
    //    is not dropped, see isResolvableCollision.
    // 3. The user excluded its place, or the place is outside the project with SKIP_NON_PROJECT_USAGES: it is dropped.
    // 4. Else it is kept: its owner writes it, and its place is a usage of the plan. Two kept usages at one place give one place.
    //
    // For example, a.txt and b.txt are renamed together and both find the same place in usage.txt:
    //   a.txt: [usage.txt] -> kept by 4, the place is shown
    //   b.txt: [usage.txt] -> dropped by 2, so the place is written once
    // The user excludes the place, and the loop runs again:
    //   a.txt: [usage.txt] -> dropped by 3
    //   b.txt: [usage.txt] -> still dropped by 2, as the place is the place of a.txt
    // So nobody writes an excluded place.
    val keptUsages = foundUsages.map { foundUsagesOfSubject ->
      val keptUsagesOfSubject = ArrayList<UsageInfo>()
      val placeKeysOfSubject = HashSet<UsagePlaceKey>()
      for (usage in foundUsagesOfSubject) {
        // Step 1.
        val place = if (isShown(usage, renamed)) { findPlace(usage) } else { null }
        if (place == null) {
          keptUsagesOfSubject.add(usage)
          continue
        }
        // A place whose range is gone has no key: its usage is never dropped as the place of an earlier subject.
        val placeKey = place.range?.let { range -> UsagePlaceKey(place.virtualFile, range.startOffset, range.endOffset) }
        // Step 2.
        if (placeKey != null && !isResolvableCollision(usage)) {
          if (placeKey in placeKeysOfEarlierSubjects) continue
          placeKeysOfSubject.add(placeKey)
        }
        val file = place.virtualFile
        // Step 3. The place is in placeKeysOfSubject already, so a later subject does not write an excluded place.
        //   a.txt: [usage.txt], excluded  -> dropped, but the key stays in placeKeysOfSubject
        //   b.txt: [usage.txt]            -> dropped by step 2
        if (ModPlanRefactoring.isExcluded(request, place)) continue
        if (skipNonProjectUsages && file != null && !projectFileIndex.isInContent(file)) continue
        // Step 4. The usage is kept: its owner writes it, and its place is shown once.
        keptUsagesOfSubject.add(usage)
        if (placeKey == null || shownPlaceKeys.add(placeKey)) usagePlaces.add(place)
      }
      // Only now: a usage is compared with the places of the earlier subjects, never with the places of its own subject.
      placeKeysOfEarlierSubjects.addAll(placeKeysOfSubject)
      keptUsagesOfSubject
    }
    val edits = ArrayList<ModPlanEdit>()
    var usageConflicts = ModPlanConflicts.EMPTY
    // Each owner makes the edits of its subject from the usages that are left.
    // One refusal refuses the whole plan.
    //   Worker.run: [w.run(), s.run()]  -> an edit for each call, and the declaration
    //   Sub.run:    []                  -> the declaration
    owners.forEachIndexed { index, [subject, owner] ->
      when (val result = owner.analyze(subject, elementsForRename, keptUsages[index])) {
        is ModPlanAnalysisResult.Refused -> return ModPlan.RefusedPlan(result.reason, subject.element(), null)
        is ModPlanAnalysisResult.Found -> {
          edits.addAll(result.edits)
          usageConflicts = usageConflicts.merge(result.conflicts)
        }
      }
    }
    // A provider can edit a file of a language that the ModPlan rename does not support. Then the whole plan is refused, and the
    // legacy rename runs. For example, a provider edits an import of a Go file. The files of the subjects need no check: a subject
    // has an owner only if its language is supported.
    val filesOfSubjects = renamed.keys.mapNotNullTo(HashSet()) { (it as? PsiFileSystemItem)?.virtualFile }
    if (ModPlanRenameLanguages.findFirstUnsupportedFile(edits, filesOfSubjects) != null) {
      return ModPlan.RefusedPlan(RefusedReason.NOT_SUPPORTED, renamed.keys.first(), null)
    }
    val elements = renamed.keys.toList()
    // As in the legacy rename: if the use scope of a renamed element holds an unloaded module,
    // the usages in it are unknown, a conflict to confirm.
    val conflicts = usageConflicts.merge(ModPlanConflicts.builder().unloadedModules(elements).build())
    val targetElement = elements.first()
    // The legacy rename checks the names after the conflicts dialog (RenameProcessor.preprocessUsages):
    // only a plan with nothing to confirm is checked.
    if (!conflicts.needsConfirmation()) {
      findRefusalOfNamesBeforeWrite(renamed)?.let { return it }
    }
    return try {
      val commandName = RefactoringBundle.message("renaming.0.1.to.2", UsageViewUtil.getType(targetElement),
                                                  DescriptiveNameUtil.getDescriptiveName(targetElement), renamed.getValue(targetElement))
      // The listeners get what is written. A collision that cannot be resolved is a conflict, not a write.
      //   [reference, text occurrence, unresolvable collision]  -> the listeners get the first two
      val writtenUsages = keptUsages.flatten().filter { it !is UnresolvableCollisionUsageInfo }
      // The listeners clean the files that the legacy RefactoringHelpers clean: the files of the code usages and the file of the target.
      // A file of a related rename with no usage keeps its unused imports. A local rename cleans nothing.
      //   Item -> LineItem, a usage in Refs.kt, a related rename of ItemTest  -> Main.kt and Refs.kt, not ItemTest.kt
      val filesForListeners = if (RenameProcessor.isConfinedToLocalScopes(keptUsages.flatten().toTypedArray(), listOf(targetElement))) {
        emptySet()
      }
      else {
        writtenUsages.filter { !it.isNonCodeUsage }.mapNotNullTo(HashSet()) { it.file } +
        listOfNotNull(targetElement.navigationElement.containingFile)
      }
      ModPlan.createPlan(edits, conflicts, commandName, REFACTORING_ID, targetElement, false, usagePlaces,
                         writeEventsForListeners(renamed, writtenUsages), filesForListeners)
    }
    // The language refuses an edit, as it refuses a write of the legacy rename.
    catch (e: IncorrectOperationException) {
      ModPlan.RefusedPlan(RefusedReason.EDIT_FAILED, targetElement, e.message)
    }
  }

  /**
   * What the write tells the listeners, as the legacy rename does: the data before the write has the primary element, every rename and
   * the usages that the plan writes. The data after it has the primary element, and every renamed element is reported to its listeners.
   * The usages are the ones that the owners found and the user did not exclude, as `BaseRefactoringProcessor.doRefactoring` reports them.
   */
  private fun writeEventsForListeners(
    renamed: Map<PsiElement, String>,
    usages: List<UsageInfo>,
  ): Supplier<ModPlanRefactoring.WriteEvent> {
    // The supplier runs at the write, later than the analysis, so it keeps pointers, not PSI.
    //   {Worker.run -> execute, Sub.run -> execute}  -> 2 pointers; the primary one is Worker.run
    val pointers = renamed.mapKeys { [element, _] -> SmartPointerManager.createPointer(element) }
    // The first renamed element is the target.
    val primaryPointer = pointers.keys.first()
    return Supplier {
      val beforeData = RefactoringEventData()
      primaryPointer.element?.let { beforeData.addElement(it) }
      beforeData.addRenames(pointers.entries.mapNotNull { [pointer, newName] -> pointer.element?.let { it to newName } }.toMap())
      beforeData.addUsages(usages)
      val changes = pointers.keys.mapNotNull { pointer ->
        pointer.element?.let { ModPlanRefactoring.ElementChange(it, ModPlanRefactoring.ElementChange.Kind.RENAMED) { pointer.element } }
      }
      ModPlanRefactoring.WriteEvent(beforeData, changes) {
        RefactoringEventData().also { afterData -> primaryPointer.element?.let { afterData.addElement(it) } }
      }
    }
  }

  companion object {
    private const val REFACTORING_ID = "refactoring.rename"
    internal val ELEMENT_GONE_PLAN: ModPlan.RefusedPlan =
      ModPlan.RefusedPlan(RefusedReason.NOT_APPLICABLE, null as PsiElement?, null)

    @JvmStatic
    fun getInstance(): ModPlanRenameRefactoring = service()

    /**
     * Builds the request of the rename of [target] to [newName].
     *
     * @param newName the new name of [target]; empty to ask the new name of the target in the form of the search options, as the legacy
     * rename dialog does
     * @param substitute whether the provider may rename another element instead of [target], such as the base method of an override, see
     * [ModPlanRenameOptions.SUBSTITUTE_TARGET]
     * @param searchScope where the rename searches the usages; null for the project
     * @param additionalRenames the elements that the caller renames with [target], by their new names, as `RenameProcessor.addElement`.
     * They are the subjects of the request after the first one. No provider substitutes or prepares them.
     */
    @JvmStatic
    @JvmOverloads
    @RequiresReadLock
    fun request(
      project: Project,
      target: PsiElement,
      newName: String,
      substitute: Boolean,
      optionValues: ModPlanOptionValues,
      searchScope: SearchScope? = null,
      additionalRenames: Map<PsiElement, String> = emptyMap(),
    ): ModPlanRequest {
      // An empty name is not set, so the form of the new name is not answered.
      var values = (if (newName.isEmpty()) optionValues else optionValues.with(ModPlanRenameOptions.NEW_NAME, newName))
        .with(ModPlanRenameOptions.SUBSTITUTE_TARGET, substitute)
      val subjects = arrayListOf(SymbolPointer.of(target))
      for ([additionalElement, additionalName] in additionalRenames) {
        values = values.with(ModPlanRenameOptions.createNewNameOption(subjects.size), additionalName)
        subjects.add(SymbolPointer.of(additionalElement))
      }
      if (searchScope == null) return ModPlanRequest(project, subjects, values)
      return ModPlanRequest(project, subjects, values, ModPlanRequest.searchScopeSupplier(searchScope))
    }

    /**
     * Whether the rename of [target] is refused before any question, because it has no name or a `vetoRenameCondition` vetoes it. As in the
     * IDE, a vetoed element that the inline rename can edit is renamed: the inline rename handlers do not check the veto.
     *
     * For example, `values()` of a Java enum is vetoed and has no inline rename, so it is refused. A key of `application.properties` is
     * vetoed too, but the inline rename can edit it, so it is renamed.
     */
    @ApiStatus.Internal
    @RequiresReadLock
    fun isVetoed(target: PsiElement): Boolean {
      return PsiElementRenameHandler.isVetoed(target) && !canRenameInline(target, findOwner(SymbolPointer.of(target)))
    }

    /** Whether the inline rename can edit the name of [target], whose owner is [owner]. */
    private fun canRenameInline(target: PsiElement, owner: ModPlanRenameProvider?): Boolean {
      // No name in the code to edit.
      //   an implicit class of Java  -> no identifier, its name is the name of its file
      //   values() of a Java enum    -> a light identifier with no range
      if (target is PsiNameIdentifierOwner && target.nameIdentifier?.textRange == null) return false
      return owner != null && owner.isInlineRenameAvailable(target, null)
    }

    /**
     * @return the element that the rename of [target] renames: the substitution of the owner of [target], such as the field of a Lombok
     * getter. The questions of the substitution take their defaults. Null if no provider owns [target], or the owner refuses it.
     */
    @ApiStatus.Internal
    @RequiresReadLock
    @RequiresBackgroundThread
    fun findRenamedElement(project: Project, target: PsiElement): PsiElement? {
      val request = request(project, target, "", substitute = true, ModPlanOptionValues.EMPTY)
      val subject = request.subjects().first()
      val owner = findOwner(subject) ?: return null
      return ModPlanCommandInterpreter.interpretHeadless(request) { chainBuilder ->
        owner.substituteRequest(chainBuilder, subject)
          .andThen { afterSubstitution, substitution -> afterSubstitution.passValue(Optional.ofNullable(substitution?.target?.element())) }
      }.orElse(null)
    }

    /**
     * @return the provider that owns [subject]: the first one in the extension order that is applicable to it; null if it is legacy only
     * for [subject], or if the ModPlan rename does not support its language, see [ModPlanRenameLanguages]. A fake element that is not a
     * [ModPlanRenameableElement] has no owner, as its `setName` cannot run on a copy. A [PomTargetPsiElement] is not such a fake element:
     * the provider writes a declared target on a copy, see [ModPlanRenameEditsUtil.createDeclaredTargetEdit].
     *
     * For example:
     * - a Java class: the Java provider is the first one whose `isOwner` accepts it, so it is the owner;
     * - an element of a language with no [ModPlanRenameSupportedLanguage]: null, the legacy rename runs;
     * - an element that the first applicable provider calls legacy only: null. The next provider is not asked.
     */
    internal fun findOwner(subject: SymbolPointer): ModPlanRenameProvider? {
      val element = subject.element()
      // A language that the ModPlan rename does not support has no owner: the legacy rename runs.
      //   a Go function  -> null, Go has no ModPlanRenameSupportedLanguage
      if (element != null && !ModPlanRenameLanguages.isSupported(element)) return null
      // A fake element whose setName cannot run on a copy has no owner, unless it writes itself:
      // a ModPlanRenameableElement or a PomTargetPsiElement.
      //   a fake element that is neither of them  -> null
      if (element is RenameableFakePsiElement && element !is PomTargetPsiElement && element !is ModPlanRenameableElement) return null
      // The first provider that owns the element. If it calls the element legacy only, the result is null: the next provider is not asked.
      //   a Java class                                   -> the provider of the Java classes
      //   a package that is the prefix of a source root  -> null, ModPlanJavaPackageRenameProvider owns it and is legacy only
      return ModPlanRenameProvider.EP_NAME.findFirstSafe { it.isOwner(subject) }?.takeUnless { it.isLegacyOnly(subject) }
    }
  }
}

/**
 * The file and the offsets of a place of a usage. A [SmartPsiFileRange] hashes only its file, and its equality takes a read action, so
 * the sets of the places hold this key.
 */
private data class UsagePlaceKey(val file: VirtualFile?, val startOffset: Int, val endOffset: Int)
