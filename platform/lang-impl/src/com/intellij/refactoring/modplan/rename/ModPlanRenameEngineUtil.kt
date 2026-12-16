// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan.rename

import com.intellij.codeInspection.options.OptMultiSelector
import com.intellij.codeInspection.options.OptPane
import com.intellij.model.SymbolPointer
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.psi.PsiBinaryFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.SmartPsiFileRange
import com.intellij.psi.createSmartFileRange
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.refactoring.RefactoringBundle
import com.intellij.refactoring.modplan.ModPlan
import com.intellij.refactoring.modplan.ModPlanAnalysisResult.RefusedReason
import com.intellij.refactoring.modplan.ModPlanChain
import com.intellij.refactoring.modplan.ModPlanChainBuilder
import com.intellij.refactoring.modplan.ModPlanOption
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.ModPlanQuestion
import com.intellij.refactoring.modplan.ModPlanRefactoring
import com.intellij.refactoring.modplan.ModPlanRequest
import com.intellij.refactoring.modplan.rename.ModPlanRenameProvider.ElementsForRename
import com.intellij.refactoring.rename.AutomaticRenamingDialog
import com.intellij.refactoring.rename.CollisionUsageInfo
import com.intellij.refactoring.rename.PsiElementRenameHandler
import com.intellij.refactoring.rename.RenameInputValidatorRegistry
import com.intellij.refactoring.rename.RenameUtil
import com.intellij.refactoring.rename.UnresolvableCollisionUsageInfo
import com.intellij.refactoring.rename.naming.AutomaticRenamer
import com.intellij.refactoring.rename.naming.AutomaticRenamerFactory
import com.intellij.refactoring.util.NonCodeUsageInfo
import com.intellij.refactoring.util.TextOccurrencesUtil
import com.intellij.usageView.UsageInfo
import com.intellij.util.IncorrectOperationException
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.concurrency.annotations.RequiresReadLock
import org.jetbrains.annotations.Nls
import java.util.IdentityHashMap

/* Helpers of the engine [ModPlanRenameRefactoring], not for providers. */

/**
 * The searches of one run of the rename. Each subject is searched once: before the questions of the related renames or in the final
 * step. The final step that runs again for an exclusion gets the same usages. The usages hold PSI, so a subject is searched again if PSI
 * changed since its search.
 */
internal class ModPlanRenameSearches {
  private class Search(val usages: List<UsageInfo>, val modificationCount: Long)

  private val searches = IdentityHashMap<SymbolPointer, Search>()

  /**
   * @param elements everything that the run renames now
   * @return what [owner] finds for [subject], see [ModPlanRenameProvider.findUsages]: the usages of the earlier search of [subject] if
   * PSI did not change since it. The earlier search keeps the [elements] that it saw. As in the legacy rename, an element that a renamer
   * adds later does not start a new search. [com.intellij.refactoring.rename.RenameProcessor.findUsages] searches the target and makes the
   * renamers, as [addRelatedRenames] does. Then [com.intellij.refactoring.rename.RenameProcessor.preprocessUsages] searches only the
   * elements of the renamers.
   */
  @RequiresReadLock
  @Synchronized
  fun findOrReuseUsages(
    subject: SymbolPointer,
    owner: ModPlanRenameProvider,
    elements: ElementsForRename,
    request: ModPlanRequest,
  ): List<UsageInfo> {
    val modificationCount = PsiModificationTracker.getInstance(request.project()).modificationCount
    // The usages hold PSI: they are good only while PSI is the same as at their search.
    //   Foo searched at modification count 7, now 7  -> the same usages
    //   Foo searched at 7, now 8                     -> a new search
    searches[subject]?.takeIf { it.modificationCount == modificationCount }?.let { return it.usages }
    val usages = owner.findUsages(subject, elements, request)
    searches[subject] = Search(usages, modificationCount)
    return usages
  }
}

/**
 * What the run renames so far, with the owner of each subject, see [ModPlanRenameRefactoring.findOwner]. The engine finds the owner of a
 * subject once, when the subject joins the run, as the safe delete passes its owners. A subject with no owner has null, and the final
 * step refuses the run as not supported. It holds pointers and providers, no PSI, so a chain continuation can keep it.
 */
internal class RenamedSubjects private constructor(
  val elements: ElementsForRename,
  private val owners: Map<SymbolPointer, ModPlanRenameProvider?>,
) {
  /** @return the owner of [subject], a subject of [elements]; null if it has none */
  fun findOwner(subject: SymbolPointer): ModPlanRenameProvider? = owners[subject]

  /**
   * @return [newElements], which hold the subjects of [elements], with the owners of these subjects and of each new one
   *
   * For example, the preparation of a Java method adds its Kotlin overrider: the overrider is new, so its owner is looked up now.
   * The Java method keeps the owner that it has.
   */
  @RequiresReadLock
  fun withElements(newElements: ElementsForRename): RenamedSubjects {
    val newOwners = IdentityHashMap(owners)
    for (subject in newElements.subjects()) {
      // containsKey, not a null check: a subject with no owner has null, and it is not looked up again.
      //   owners {Worker.run -> the Java provider, goFunc -> none}, new elements [Worker.run, goFunc, Sub.run]
      //   -> only Sub.run is looked up
      if (!newOwners.containsKey(subject)) {
        newOwners[subject] = ModPlanRenameRefactoring.findOwner(subject)
      }
    }
    return RenamedSubjects(newElements, newOwners)
  }

  companion object {
    /** @return [elements] with [owner] as the owner of [target], and the owner of each other subject */
    @RequiresReadLock
    fun of(elements: ElementsForRename, target: SymbolPointer, owner: ModPlanRenameProvider): RenamedSubjects {
      val owners = IdentityHashMap<SymbolPointer, ModPlanRenameProvider?>()
      owners[target] = owner
      return RenamedSubjects(ElementsForRename.EMPTY, owners).withElements(elements)
    }
  }
}

/**
 * @return whether the rename cannot write [element], as [ModPlanRefactoring.isInReadOnlyContainer] decides; a binary file itself can be
 * renamed, as the rename changes only its name and keeps its bytes. For example, the rename of the Compose resource property
 * `Res.font.test` renames the font `test.ttf` too.
 */
internal fun isInReadOnlyContainerForRename(element: PsiElement): Boolean {
  // A binary file is read-only only in a file system that cannot be written.
  //   test.ttf in the project  -> false, it gets the new name
  //   test.ttf in a jar        -> true
  if (element is PsiBinaryFile) return element.virtualFile?.fileSystem?.isReadOnly != false
  return ModPlanRefactoring.isInReadOnlyContainer(element)
}

/**
 * The refusal of the target before its analysis
 */
internal fun findRefusalOfTargetBeforeAnalysis(target: SymbolPointer, newName: String): ModPlan.RefusedPlan? {
  // A target that is gone: refused as not applicable, with no message.
  //   the file was deleted while the user answered  -> NOT_APPLICABLE, no message
  val element = target.element() ?: return ModPlanRenameRefactoring.ELEMENT_GONE_PLAN
  // A provider owns the element, so it has a processor.
  fun notApplicable(message: @NlsContexts.DialogMessage String? = null) = ModPlan.RefusedPlan(RefusedReason.NOT_APPLICABLE, element, message)
  // The general reasons of the legacy rename, with its message.
  //   a package of a library  -> "Selected package is not located inside the project"
  PsiElementRenameHandler.getRenameErrorMessage(element.project, null, element, true)?.let { return notApplicable(it) }
  // A compiled or binary element, or an element in a file system that cannot be written, such as a jar.
  if (isInReadOnlyContainerForRename(element)) return notApplicable()
  // A name that an input validator refuses, with its message.
  //   a file renamed to an ignored name  -> "Trying to create a directory with ignored name, result will not be visible"
  RenameInputValidatorRegistry.getInputErrorValidator(element)?.`fun`(newName)?.let { return notApplicable(it) }
  // A name that the language does not accept.
  //   the method run renamed to 1run  -> NOT_APPLICABLE
  if (!RenameUtil.isValidName(element.project, element, newName)) {
    // isValidName gives no message. checkRename gives the message of an element that checks its name, and none for another element.
    val message = try {
      RenameUtil.checkRename(element, newName)
      null
    }
    catch (e: IncorrectOperationException) {
      e.message
    }
    return notApplicable(message)
  }
  return null
}

/**
 * @param searchStorage keeps the answers about the search in comments and in text occurrences, as the rename dialog does; null if no
 *                      setting keeps them
 * @param nameToAsk     the start value of the new name, if the form of the search also asks the new name of [target], as the rename
 *                      dialog does; null if the caller gave the new name
 * @return the standard questions of the rename of [target], as the rename dialog shows them: one form of the search in comments,
 * and in text occurrences where they can be searched; then, if a factory with a checkbox renames something with the target, one form
 * that chooses the factories, see [ModPlanRenameOptions.RENAMERS], kept in their settings. Which elements a renamer renames, the
 * engine asks later, with one `RelatedRenamesQuestion` for each renamer
 */
@RequiresReadLock
internal fun createRenameQuestions(target: PsiElement, searchStorage: ModPlanQuestion.Storage?, nameToAsk: String?): List<ModPlanQuestion> {
  // The search options. Text occurrences are offered only where the element can have them.
  //   a Java class           -> [comments, text occurrences]
  //   a Java local variable  -> [comments]
  val searchOptions = if (TextOccurrencesUtil.isSearchTextOccurrencesEnabled(target)) {
    listOf(ModPlanRenameOptions.SEARCH_IN_COMMENTS, ModPlanRenameOptions.SEARCH_TEXT_OCCURRENCES)
  }
  else {
    listOf(ModPlanRenameOptions.SEARCH_IN_COMMENTS)
  }
  // The form of the search, with the new name first if the caller gave none. The new name starts as the default of a copy of the
  // option, because an LSP form loads no storage. The copy has the id of NEW_NAME, so the answer is the value of NEW_NAME.
  //   no name, a Java class Foo  -> [new name: Foo, comments, text occurrences]
  val searchQuestion = if (nameToAsk == null) {
    ModPlanQuestion.Form.of(searchOptions, searchStorage)
  }
  else {
    val newNameOption = ModPlanOption.text(ModPlanRenameOptions.NEW_NAME.id, nameToAsk, ModPlanRenameOptions.NEW_NAME.description)
    ModPlanQuestion.Form.of(listOf(newNameOption) + searchOptions, searchStorage)
  }
  val dumbService = DumbService.getInstance(target.project)
  // The factories that the dialog shows a checkbox for. A factory with no checkbox is not asked about: RENAMERS turns it on by its id.
  //   Foo: variables (checkbox), inheritors (checkbox), Kotlin variables of a Java class (no checkbox)
  //   -> the form asks about the first two
  val factoriesWithCheckbox = AutomaticRenamerFactory.EP_NAME.extensionList.filter { factory ->
    factory.optionId != null && factory.optionName != null && dumbService.isUsableInCurrentContext(factory) && factory.isApplicable(target)
  }
  if (factoriesWithCheckbox.isEmpty()) return listOf(searchQuestion)
  val choicesById = LinkedHashMap<String, ModPlanQuestion.Choice>()
  for (factory in factoriesWithCheckbox) {
    val id = factory.optionId!!
    // The factories that share an id are one item, with the name of the first one.
    //   Java variables and Kotlin variables, both applicable, both with the id renameVariables  -> one item
    choicesById.putIfAbsent(id, ModPlanQuestion.Choice(id, factory.optionName!!, null))
  }
  val pane = OptPane.pane(OptPane.multiSelector(ModPlanRenameOptions.RENAMERS.id, choicesById.values.toList(),
                                                OptMultiSelector.SelectionMode.MULTIPLE_OR_EMPTY))
  val renamersQuestion = ModPlanQuestion.Form(pane, listOf(ModPlanRenameOptions.RENAMERS),
                                              RenamersStorage(choicesById.keys.toList(), factoriesWithCheckbox))
  return listOf(searchQuestion, renamersQuestion)
}

/**
 * Keeps the choice of the factories in their settings, as the checkboxes of the rename dialog do. The start value also turns on the
 * factories with no checkbox, which the form does not show.
 *
 * For example, the form shows the factories `A` (on in the settings) and `B` (off), and the factory `C` has no checkbox. The start
 * value turns on `A` and `C`, and shows `B` as off. If the user turns `B` on, `store` turns it on in the settings. `C` has no setting.
 *
 * @param askedIds  the ids that the form shows
 * @param factories the factories with a checkbox of the form
 */
private class RenamersStorage(
  private val askedIds: List<String>,
  private val factories: List<AutomaticRenamerFactory>,
) : ModPlanQuestion.Storage {
  override fun load(options: ModPlanOptionValues): ModPlanOptionValues {
    // Every id that is on in the settings, with the factories that have no checkbox.
    //   settings: renameVariables on, renameInheritors off; a factory with no checkbox has the id C
    //   enabledIds  -> [renameVariables, C]
    val enabledIds = ModPlanRenameOptions.findRenamerIds(AutomaticRenamerFactory::isEnabled)
    val withEnabledIds = ModPlanRenameOptions.withRenamers(options, enabledIds)
    // The asked ids that are off are written as "-id": the form shows them, and they are known as answered.
    //   the value  -> C
    //                 renameVariables
    //                 -renameInheritors
    return withEnabledIds.withChosenKeys(ModPlanRenameOptions.RENAMERS, askedIds, askedIds.filter { it in enabledIds })
  }

  override fun store(answers: ModPlanOptionValues) {
    val chosenIds = ModPlanRenameOptions.getRenamerIds(answers)
    // Only the factories of the form have a setting.
    //   the user turns renameInheritors on  -> its setting is on
    for (factory in factories) {
      factory.isEnabled = factory.optionId in chosenIds
    }
  }
}

/**
 * The place of [usage] that a preview shows and the user may exclude; null for a collision that cannot be resolved.
 *
 * For example, the rename of `target.txt` finds the name inside `one.xml`: the place is the range of the name in `one.xml`. A
 * collision that cannot be resolved has no place: no edit belongs to it, so there is nothing to exclude. It becomes a conflict.
 */
internal fun findPlace(usage: UsageInfo): SmartPsiFileRange? {
  val element = usage.element
  if (element == null || usage is UnresolvableCollisionUsageInfo) return null
  return element.createSmartFileRange(usage.rangeInElement)
}

/**
 * A usage at an element that the run renames is not shown, unless it is a text occurrence or has an edit of its own.
 *
 * For example, the search of `target.txt` also gives a usage at `target.txt` itself. The preview shows the file as a renamed
 * element already, so the usage is not shown, and the user cannot exclude it. The owner still gets it. A usage at `other.txt` that
 * has its own edit, a [ModPlanWritableUsageInfo], is shown, also if `other.txt` is renamed too.
 */
internal fun isShown(usage: UsageInfo, renamed: Map<PsiElement, String>): Boolean =
  usage is NonCodeUsageInfo || usage is ModPlanWritableUsageInfo || usage.element !in renamed

/**
 * Whether an edit resolves the collision that [usage] is, so the usage stays if a usage of an earlier subject has the same place. Another
 * usage does not stay there: two usages at one place are one reference that two subjects found, such as a call that a method and its
 * overrider both find. The engine keeps the first.
 *
 * Two usages at one place:
 * - a reference of `a.txt` and a reference of `b.txt`: the same reference found twice, the second one is dropped;
 * - a reference of `a.txt` and a resolvable collision of `b.txt`: two different edits, both stay.
 */
internal fun isResolvableCollision(usage: UsageInfo): Boolean =
  usage is CollisionUsageInfo && usage !is UnresolvableCollisionUsageInfo

/**
 * The refusal of [renamed], the elements by their new names, before the write. As the legacy rename does after its conflicts, the
 * language refuses a name that it cannot write, such as a keyword.
 */
internal fun findRefusalOfNamesBeforeWrite(renamed: Map<PsiElement, String>): ModPlan.RefusedPlan? {
  for ([element, newName] in renamed) {
    try {
      RenameUtil.checkRename(element, newName)
    }
    catch (e: IncorrectOperationException) {
      return ModPlan.RefusedPlan(RefusedReason.NOT_APPLICABLE, element, e.message)
    }
  }
  return null
}

/**
 * Asks what the renamers of every subject of [renamedSubjects] rename, then adds the chosen elements and prepares them, as the legacy rename
 * adds the elements of its renamers after their dialogs. It asks one question for each renamer that has something to rename.
 *
 * A renamer gets the usages of its subject, so the search of each subject that a factory is applicable to runs here, before the
 * questions. The renamers are made again after the questions, as a function after a question does not keep what it changes.
 *
 * @param searches the searches of the run: the final step does not search again a subject that is searched here
 * @return everything that the run renames
 */
internal fun addRelatedRenames(
  chainBuilder: ModPlanChainBuilder,
  renamedSubjects: RenamedSubjects,
  searches: ModPlanRenameSearches,
): ModPlanChain<RenamedSubjects> {
  val request = chainBuilder.request
  val renamers = createRenamers(request, renamedSubjects, searches)
  if (renamers.isEmpty()) return chainBuilder.passValue(renamedSubjects)
  val questionsToAsk = renamers.filter { it.renamer.hasAnythingToRename() }.mapIndexed { index, renamerOfFactory ->
    val renamer = renamerOfFactory.renamer
    val keys = createKeysOfElements(renamerOfFactory.factoryId, renamer)
    val fileLabels = findFileLabels(renamer.elements)
    val suggestedRenames = renamer.elements.mapNotNull { element ->
      val key = keys[element] ?: return@mapNotNull null
      val newName = renamer.getNewName(element) ?: return@mapNotNull null
      SuggestedRename(key, labelOf(element), newName, element.containingFile?.virtualFile?.let(fileLabels::get))
    }
    RelatedRenamesQuestion(renamerOfFactory.factoryId, renamer.dialogDescription, suggestedRenames, renamer.isSelectedByDefault) { currentValues ->
      createRenamers(ModPlanChain.withOptionValues(request, currentValues), renamedSubjects, searches)
        .filter { it.renamer.hasAnythingToRename() }.getOrNull(index)?.renamer
    }
  }
  return chainBuilder.askAll(questionsToAsk) { afterQuestions ->
    val answeredRequest = afterQuestions.request
    val chosenRenames = findElementsThatRenamersRenameWithChoice(answeredRequest, createRenamers(answeredRequest, renamedSubjects, searches))
    searchAndPrepareChosenRenames(afterQuestions, renamedSubjects, chosenRenames, searches)
  }
}

/**
 * Searches each element of [chosenRenames], then adds the ones that stay to [renamedSubjects] and prepares them
 *
 * No edit resolves such a collision, so the element cannot get its new name. Example: the rename of the class `D` to `A` suggests the
 * rename of the property `d` to `a`, and the class has a property `a` already. For another subject [ModPlanRenameProvider.analyze]
 * reports the collision as a conflict.
 * Nothing shows the element that is left out. A chosen element with no owner stays with no search, as the legacy rename renames it,
 * and the final step refuses the run as not supported. Only a chosen element is prepared: in the legacy rename an element that
 * the rename of another one adds renames nothing more.
 *
 * As in the legacy rename, the final step does not search the other subjects again. A decision that reads all renamed elements, such as
 * the Java form of a static import of overloads, is in [ModPlanRenameProvider.analyze].
 */
private fun searchAndPrepareChosenRenames(
  chainBuilder: ModPlanChainBuilder,
  renamedSubjects: RenamedSubjects,
  chosenRenames: ElementsForRename,
  searches: ModPlanRenameSearches,
): ModPlanChain<RenamedSubjects> {
  val request = chainBuilder.request
  // All the chosen elements are renamed in every search, so a search sees the final names.
  //   chosen [d -> a, e -> b]  -> d is searched with {D -> A, d -> a, e -> b} renamed
  val withChosen = renamedSubjects.withElements(renamedSubjects.elements.plus(chosenRenames))
  // An element with no owner is not searched and stays: the final step refuses it. An element with an unresolvable collision is dropped.
  //   d -> a, the class has a property a already  -> an unresolvable collision, d is dropped
  val subjectsWithCollision = chosenRenames.subjects().filter { subject ->
    val owner = withChosen.findOwner(subject) ?: return@filter false
    searches.findOrReuseUsages(subject, owner, withChosen.elements, request).any { it is UnresolvableCollisionUsageInfo }
  }
  // The dropped elements keep their names. The searches above stay: they ran with all the chosen elements.
  //   chosen [d -> a, e -> b], d is dropped  -> keptRenames is [e -> b]
  val keptRenames = subjectsWithCollision.fold(chosenRenames) { renames, subject -> renames.without(subject) }
  val withKept = withChosen.withElements(renamedSubjects.elements.plus(keptRenames))
  // Each prepare gets what the one before it added.
  //   chosen [d -> a, e -> b], d is dropped  -> prepare(e)
  return keptRenames.subjects().fold(chainBuilder.passValue(withKept)) { chain, subject ->
    chain.andThen { afterPrevious, current -> prepareSubject(afterPrevious, subject, current) }
  }
}

/**
 * Adds what every provider of [subject] renames with it to [renamedSubjects], as the legacy rename lets every processor of an element
 * add to the rename, see [ModPlanRenameProvider.prepare]. The owner of [subject] goes first, then every other provider, as
 * `allForElement` gives the legacy processors. A provider that does not add to the rename of [subject] passes. A subject with no owner
 * is not prepared. The new name of [subject] is the one in [renamedSubjects]. The engine finds the owner of each element that is added.
 *
 * For example, a Java method is prepared: the Java provider, its owner, adds the Java overriders. Then every other provider is asked.
 * One that does not add to the rename of a Java method passes; one that does, adds its elements, such as overriders of its language.
 */
internal fun prepareSubject(chainBuilder: ModPlanChainBuilder, subject: SymbolPointer, renamedSubjects: RenamedSubjects): ModPlanChain<RenamedSubjects> {
  // No owner: nothing prepares the subject. The final step refuses the run.
  val owner = renamedSubjects.findOwner(subject) ?: return chainBuilder.passValue(renamedSubjects)
  // The owner first, as the legacy processor of the element goes first in allForElement.
  //   owner = the provider of the Java methods  -> [it, then every other provider in the extension order]
  val providers = listOf(owner) + ModPlanRenameProvider.EP_NAME.extensionList.filter { it !== owner }
  // At the end the owners of the added elements are looked up, see RenamedSubjects.withElements.
  return providers.fold(chainBuilder.passValue(renamedSubjects.elements)) { chain, provider ->
    chain.andThen { afterProvider, prepared ->
      // The engine removes a subject only for a dropped related rename, before the prepare.
      // This guards a provider that returns the elements without the subject.
      if (prepared.newNameOf(subject) == null) return@andThen afterProvider.passValue(prepared)
      provider.prepare(afterProvider, subject, owner, prepared)
    }
  }.andThen { afterProviders, prepared -> afterProviders.passValue(renamedSubjects.withElements(prepared)) }
}

/**
 * A renamer with the [AutomaticRenamerFactory.getOptionId] of the factory that made it: the lines of
 * [ModPlanRenameOptions.RELATED_RENAMES] name the renamer by it.
 */
private class RenamerOfFactory(val factoryId: String, val renamer: AutomaticRenamer)

/** @return the renamer factories that [ModPlanRenameOptions.RENAMERS] of [request] turns on */
private fun findEnabledFactories(request: ModPlanRequest): List<AutomaticRenamerFactory> {
  val renamerIds = ModPlanRenameOptions.getRenamerIds(request.optionValues())
  if (renamerIds.isEmpty()) return emptyList()
  val dumbService = DumbService.getInstance(request.project())
  return AutomaticRenamerFactory.EP_NAME.extensionList.filter { factory ->
    dumbService.isUsableInCurrentContext(factory) && factory.optionId in renamerIds
  }
}

/**
 * @return the renamers of every subject of [renamedSubjects] that a factory of [request] is applicable to and that has an owner. Each
 * applicable factory makes one renamer with the usages of the subject from [searches], as the legacy rename does, so each renamer keeps
 * the id of its factory. As in the legacy rename, one with only synthetic elements to rename is not asked about, but
 * it renames them. A renamer does not suggest an element that [renamedSubjects] renames already, such as an accessor that the preparation
 * of a field adds: a question about it would change nothing.
 *
 * A subject gets a renamer of a factory if all three are true:
 * - the factory is on in [ModPlanRenameOptions.RENAMERS] of [request];
 * - the factory is applicable to the element of the subject;
 * - the subject has an owner, as the owner searches the usages that the renamer needs.
 *
 * For example, the run renames the field `label` already, and a renamer suggests `label`. The renamer is told not to rename it: the
 * user is not asked about it, and the name of the run stays.
 */
private fun createRenamers(
  request: ModPlanRequest,
  renamedSubjects: RenamedSubjects,
  searches: ModPlanRenameSearches,
): List<RenamerOfFactory> {
  val factories = findEnabledFactories(request)
  if (factories.isEmpty()) return emptyList()
  val elementsForRename = renamedSubjects.elements
  val renamed = elementsForRename.elements() ?: emptyMap()
  // The subjects that a factory is applicable to and that have an owner: only an owner can search.
  //   renamed {Foo, run}, the variables factory is applicable to a class  -> [Foo]
  val subjectsOfRenamers = elementsForRename.subjects().filter { subject ->
    val element = subject.element()
    element != null && factories.any { it.isApplicable(element) }
  }.mapNotNull { subject -> renamedSubjects.findOwner(subject)?.let { owner -> subject to owner } }
  // Every subject is searched before the first renamer is made.
  val usagesOfSubjects = subjectsOfRenamers.map { [subject, owner] ->
    searches.findOrReuseUsages(subject, owner, elementsForRename, request)
  }
  return subjectsOfRenamers.flatMapIndexed { index, [subject, _] ->
    val element = subject.element() ?: return@flatMapIndexed emptyList()
    val newName = elementsForRename.newNameOf(subject) ?: return@flatMapIndexed emptyList()
    factories.filter { it.isApplicable(element) }.map { factory ->
      val renamer = factory.createRenamer(element, newName, usagesOfSubjects[index])
      // The run renames this element already: the renamer must not ask about it or change its name.
      //   the run renames the field label, the renamer suggests label -> title  -> the renamer drops label
      renamer.elements.filter { it in renamed && renamer.getNewName(it) != null }.forEach(renamer::doNotRename)
      RenamerOfFactory(factory.optionId!!, renamer)
    }
  }
}

/**
 * @return the elements that [renamers] rename with the choice of [request], by their new names: every suggested one, or the chosen ones,
 * see [ModPlanRenameOptions.RELATED_RENAMES]; not a read-only one, such as an element of a library. The renamers do not suggest the
 * elements that the run renames already, see [createRenamers]. An element whose new name collides is in the result:
 * [searchAndPrepareChosenRenames] leaves it out after its search.
 *
 * For example, if a renamer suggests the variable `foo` in a file of the project and the variable `foo` in the sources of a library,
 * the first one is in the result. The second one is read-only, so it keeps its name.
 */
private fun findElementsThatRenamersRenameWithChoice(
  request: ModPlanRequest,
  renamers: List<RenamerOfFactory>,
): ElementsForRename {
  if (renamers.isEmpty()) return ElementsForRename.EMPTY
  // The renamers get the answers first, then they are read.
  renamers.forEach { applyChoiceOfRelatedRenamesToRenamer(it, request.optionValues()) }
  var relatedRenames = ElementsForRename.EMPTY
  for (renamer in renamers.map { it.renamer }) {
    for (element in renamer.elements) {
      val newName = renamer.getNewName(element) ?: continue
      // A suggested element of a library keeps its name.
      //   foo in /src/Main.java        -> in the result
      //   foo in the sources of a jar  -> not in the result
      if (!isInReadOnlyContainerForRename(element)) {
        relatedRenames = relatedRenames.plus(SymbolPointer.of(element), newName)
      }
    }
  }
  return relatedRenames
}

/**
 * Applies the choice of [options] to the renamer of [renamerOfFactory]: every suggested name if [ModPlanRenameOptions.RELATED_RENAMES] has
 * no value, else the names of its lines; an element that it has no new name for, or an empty one, keeps its name. An element with no key
 * is not asked about, so it keeps the suggested name, see [createKeysOfElements].
 */
private fun applyChoiceOfRelatedRenamesToRenamer(renamerOfFactory: RenamerOfFactory, options: ModPlanOptionValues) {
  // No answer at all: a headless run. Every suggested rename is made.
  //   RELATED_RENAMES has no value  -> foo -> bar, myFoo -> myBar
  if (!options.has(ModPlanRenameOptions.RELATED_RENAMES)) return
  val chosenRenames = ModPlanRenameOptions.parseRelatedRenames(options.get(ModPlanRenameOptions.RELATED_RENAMES))
  val renamer = renamerOfFactory.renamer
  val keys = createKeysOfElements(renamerOfFactory.factoryId, renamer)
  for (element in renamer.elements) {
    // The renamer suggests no name for it: nothing to choose.
    if (renamer.getNewName(element) == null) continue
    // No key: nobody was asked about it, the suggested name stays.
    val key = keys[element] ?: continue
    val newName = chosenRenames[key]
    // No line or an empty name: the user did not choose it.
    //   only "<key of myFoo><TAB>myBaz"  -> foo keeps its name, it has no line
    //   "<key of foo><TAB>"              -> foo keeps its name, the name is empty
    //   "<key of myFoo><TAB>myBaz"       -> myFoo becomes myBaz
    if (newName.isNullOrEmpty()) {
      renamer.doNotRename(element)
    }
    else {
      renamer.setRename(element, newName)
    }
  }
}

/**
 * A rename that a renamer suggests, for the fallback form of [RelatedRenamesQuestion].
 *
 * @property key the key of the element in [ModPlanRenameOptions.RELATED_RENAMES]
 * @property label the old name of the element and its line, see [labelOf]
 * @property file the label of the file of the element, see [findFileLabels]; null for an element without a file
 */
private class SuggestedRename(val key: String, val label: @Nls String, val newName: String, val file: @Nls String?)

/**
 * @return the keys of the elements of [renamer] by the elements, see [ModPlanRenameOptions.formatKeyOf]. An element whose key another element of
 * the renamer also has gets none, as one answer would overwrite the other. For example, two light accessors can give the offset of their field.
 *
 * A key is the factory id, the path of the file, the line and the column: `renameAccessors /src/Item.java:2:18`. If two elements of the
 * renamer have this key, neither gets a key. Then the fallback form has no row for them, so no answer of the dialog says anything about
 * them, and both get the suggested names.
 */
@RequiresReadLock
private fun createKeysOfElements(factoryId: String, renamer: AutomaticRenamer): Map<PsiNamedElement, String> {
  val keys = renamer.elements.mapNotNull { element -> ModPlanRenameOptions.formatKeyOf(factoryId, element)?.let { element to it } }
  // Two elements with one key cannot be told apart in the answers.
  //   getName and setName of Lombok, both at renameAccessors /src/Item.java:2:18  -> neither has a key
  val repeatedKeys = keys.groupingBy { it.second }.eachCount().filterValues { it > 1 }.keys
  return keys.filter { it.second !in repeatedKeys }.toMap()
}

/** @return the name of [element] and the 1-based number of its line, such as `foo (line 12)`; only the name if its file has no document */
@RequiresReadLock
private fun labelOf(element: PsiNamedElement): @Nls String {
  @Suppress("HardCodedStringLiteral") val name = element.name.orEmpty()
  val file = element.containingFile ?: return name
  val document = PsiDocumentManager.getInstance(file.project).getDocument(file) ?: return name
  val lineNumber = (document.getLineNumber(element.textOffset) + 1).toString()
  return RefactoringBundle.message("modplan.rename.related.rename.0.line.1", name, lineNumber)
}

/**
 * @return the label of the file of each of [elements]: the name of the file, or its path in the project if another file of [elements]
 * has the same name. For example, `A.java`, and `src/a/Util.java` and `test/a/Util.java`.
 */
@RequiresReadLock
private fun findFileLabels(elements: List<PsiElement>): Map<VirtualFile, @Nls String> {
  val files = elements.mapNotNullTo(LinkedHashSet()) { it.containingFile?.virtualFile }
  val repeatedNames = files.groupingBy { it.name }.eachCount().filterValues { it > 1 }.keys
  val basePath = elements.firstOrNull()?.project?.basePath
  return files.associateWith { file ->
    if (file.name !in repeatedNames) {
      file.name
    }
    else {
      basePath?.let { FileUtil.getRelativePath(it, file.path, '/') } ?: file.presentableUrl
    }
  }
}

/**
 * The choice of what one renamer renames, with the dialog of the legacy rename. The answer adds a line to
 * [ModPlanRenameOptions.RELATED_RENAMES] for every element of the renamer: its new name, or an empty one for an element that keeps its
 * name. A cancelled dialog renames none of them, as in the legacy rename, which goes on.
 *
 * The question keeps no renamer, as a renamer holds PSI: [ask] makes it again with [findRenamer], in a modal progress. [findRenamer]
 * uses the usages of the searches of the chain, and searches again only if PSI changed since them.
 *
 * @property factoryId the [AutomaticRenamerFactory.getOptionId] of the factory of the renamer
 * @property description the description of the dialog of the renamer, the label of the fallback form
 * @property suggestedRenames the renames that the renamer suggests: the question is about their elements, and the fallback form shows them
 * @property selectedByDefault whether the fallback form starts with all [suggestedRenames] chosen, as [AutomaticRenamingDialog] does
 */
private class RelatedRenamesQuestion(
  private val factoryId: String,
  private val description: @NlsContexts.Label String,
  private val suggestedRenames: List<SuggestedRename>,
  private val selectedByDefault: Boolean,
  private val findRenamer: (ModPlanOptionValues) -> AutomaticRenamer?,
) : ModPlanQuestion.Custom {
  override fun options(): List<ModPlanOption<*>> = listOf(ModPlanRenameOptions.RELATED_RENAMES)

  /**
   * Answered if the answers decide about every element of the renamer, as another renamer answers the same option.
   *
   * For example, the renamers of the variables and of the inheritors both ask. After the dialog of the variables the option has a
   * value, with the keys of the variables only. The keys of the inheritors are not in it, so their question is still asked.
   */
  override fun isAnswered(currentValues: ModPlanOptionValues): Boolean {
    val answeredElementKeys = currentValues.answeredKeys(ModPlanRenameOptions.RELATED_RENAMES).map { it.substringBeforeLast('	') }
    // The option is one for all renamers, so "it has a value" is not enough: the keys of this renamer must be in it.
    //   the value has the keys of the variables, this question is about the inheritors  -> not answered
    return currentValues.has(ModPlanRenameOptions.RELATED_RENAMES) && answeredElementKeys.containsAll(suggestedRenames.map { it.key })
  }

  /**
   * A row for each suggested rename, in a group of its file: a checkbox and under it an edit box of the new name. The chosen elements get
   * the names of their edit boxes, the others keep their names.
   */
  override fun fallback(): ModPlanQuestion.Form? {
    if (suggestedRenames.isEmpty()) return null
    val option = ModPlanRenameOptions.RELATED_RENAMES
    val rows = suggestedRenames.map { rename -> ModPlanQuestion.ValueRow(rename.key, rename.label, rename.file) }
    // The start values of the form: every suggested name; a row is chosen if the dialog of the renamer starts with all rows chosen.
    val storage = object : ModPlanQuestion.Storage {
      override fun load(optionValues: ModPlanOptionValues): ModPlanOptionValues =
        suggestedRenames.fold(optionValues) { values, rename -> values.withValue(option, rename.key, selectedByDefault, rename.newName) }

      override fun store(answers: ModPlanOptionValues) {
      }
    }
    return ModPlanQuestion.Form.ofValueRows(option, description, RefactoringBundle.message("automatic.renaming.dialog.new.name.label"), rows,
                                            storage)
  }

  @RequiresEdt
  override fun ask(project: Project, currentValues: ModPlanOptionValues): ModPlanOptionValues {
    // The renamer is made again: the question keeps no PSI.
    val renamer = runWithModalProgressBlocking(project, RefactoringBundle.message("rename.title")) {
      readAction { findRenamer(currentValues) }
    } ?: return currentValues
    val accepted = AutomaticRenamingDialog(project, renamer).showAndGet()
    // A line for every element with a key: the new name, or an empty one if it is not chosen or the dialog is cancelled.
    //   accepted, foo -> bar chosen, myFoo not chosen  -> "<key of foo><TAB>bar", "<key of myFoo><TAB>"
    //   cancelled                                      -> "<key of foo><TAB>", "<key of myFoo><TAB>"
    val lines = runReadActionBlocking {
      val keys = createKeysOfElements(factoryId, renamer)
      renamer.elements.filter { it in keys }.mapNotNull {
        ModPlanRenameOptions.formatRelatedRename(factoryId, it, if (accepted) renamer.getNewName(it).orEmpty() else "")
      }
    }
    // The lines of the renamers that asked before stay.
    val allLines = (currentValues.get(ModPlanRenameOptions.RELATED_RENAMES).lines().filter { it.isNotEmpty() } + lines).distinct()
    return currentValues.with(ModPlanRenameOptions.RELATED_RENAMES, allLines.joinToString("\n"))
  }
}
