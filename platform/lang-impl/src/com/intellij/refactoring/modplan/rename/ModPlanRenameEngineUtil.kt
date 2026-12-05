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
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.SmartPsiFileRange
import com.intellij.psi.createSmartFileRange
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.refactoring.RefactoringBundle
import com.intellij.refactoring.modplan.ModPlan
import com.intellij.refactoring.modplan.ModPlanAnalysisResult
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

  /** @return [newElements], which hold the subjects of [elements], with the owners of these subjects and of each new one */
  @RequiresReadLock
  fun withElements(newElements: ElementsForRename): RenamedSubjects {
    val newOwners = IdentityHashMap(owners)
    for (subject in newElements.subjects()) {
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
 * The refusal of the target before its analysis: one of a library; the general reasons of the legacy rename, such as an element out of
 * the project; a name that the language does not accept.
 */
internal fun findRefusalOfTargetBeforeAnalysis(target: SymbolPointer, newName: String): ModPlan.RefusedPlan? {
  val element = target.element() ?: return ModPlanRenameRefactoring.ELEMENT_GONE_PLAN
  // A provider owns the element, so it has a processor.
  fun notApplicable(message: @NlsContexts.DialogMessage String? = null) = ModPlan.RefusedPlan(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, element, message)
  PsiElementRenameHandler.getRenameErrorMessage(element.project, null, element, true)?.let { return notApplicable(it) }
  if (ModPlanRefactoring.isInReadOnlyContainer(element)) return notApplicable()
  RenameInputValidatorRegistry.getInputErrorValidator(element)?.`fun`(newName)?.let { return notApplicable(it) }
  if (!RenameUtil.isValidName(element.project, element, newName)) {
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
 * @return the standard questions of the rename of [target], as the rename dialog shows them: one form of the search in comments,
 * and in text occurrences where they can be searched; then, if a factory with a checkbox renames something with the target, one form
 * that chooses the factories, see [ModPlanRenameOptions.RENAMERS], kept in their settings. Which elements a renamer renames, the
 * engine asks later, with one `RelatedRenamesQuestion` for each renamer
 */
@RequiresReadLock
internal fun createRenameQuestions(target: PsiElement, searchStorage: ModPlanQuestion.Storage?): List<ModPlanQuestion> {
  val searchOptions = if (TextOccurrencesUtil.isSearchTextOccurrencesEnabled(target)) {
    listOf(ModPlanRenameOptions.SEARCH_IN_COMMENTS, ModPlanRenameOptions.SEARCH_TEXT_OCCURRENCES)
  }
  else {
    listOf(ModPlanRenameOptions.SEARCH_IN_COMMENTS)
  }
  val searchQuestion = ModPlanQuestion.Form.of(searchOptions, searchStorage)
  val dumbService = DumbService.getInstance(target.project)
  val factoriesWithCheckbox = AutomaticRenamerFactory.EP_NAME.extensionList.filter { factory ->
    factory.optionId != null && factory.optionName != null && dumbService.isUsableInCurrentContext(factory) && factory.isApplicable(target)
  }
  if (factoriesWithCheckbox.isEmpty()) return listOf(searchQuestion)
  val choicesById = LinkedHashMap<String, ModPlanQuestion.Choice>()
  for (factory in factoriesWithCheckbox) {
    val id = factory.optionId!!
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
 * @param askedIds  the ids that the form shows
 * @param factories the factories with a checkbox of the form
 */
private class RenamersStorage(
  private val askedIds: List<String>,
  private val factories: List<AutomaticRenamerFactory>,
) : ModPlanQuestion.Storage {
  override fun load(options: ModPlanOptionValues): ModPlanOptionValues {
    val enabledIds = ModPlanRenameOptions.renamerIds(AutomaticRenamerFactory::isEnabled)
    val withEnabledIds = ModPlanRenameOptions.withRenamers(options, enabledIds)
    return withEnabledIds.withChosenKeys(ModPlanRenameOptions.RENAMERS, askedIds, askedIds.filter { it in enabledIds })
  }

  override fun store(answers: ModPlanOptionValues) {
    val chosenIds = ModPlanRenameOptions.renamerIds(answers)
    for (factory in factories) {
      factory.isEnabled = factory.optionId in chosenIds
    }
  }
}

/** The place of [usage] that a preview shows and the user may exclude; null for a collision that cannot be resolved. */
internal fun findPlace(usage: UsageInfo): SmartPsiFileRange? {
  val element = usage.element
  if (element == null || usage is UnresolvableCollisionUsageInfo) return null
  return element.createSmartFileRange(usage.rangeInElement)
}

/** A usage at an element that the run renames is not shown, unless it is a text occurrence or has an edit of its own. */
internal fun isShown(usage: UsageInfo, renamed: Map<PsiElement, String>): Boolean =
  usage is NonCodeUsageInfo || usage is ModPlanWritableUsageInfo || usage.element !in renamed

/**
 * Whether an edit resolves the collision that [usage] is, so the usage stays if a usage of an earlier subject has the same place. Another
 * usage does not stay there: two usages at one place are one reference that two subjects found, such as a call that a method and its
 * overrider both find. The engine keeps the first.
 *
 * Example: the field `isUTM` and the parameter `UTM` both become `utm` in `isUTM = UTM`. The field finds `isUTM` as its reference and
 * writes `utm`. The parameter finds the same place as a reference that it hides and writes `this.utm`. The plan needs both edits.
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
      return ModPlan.RefusedPlan(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, element, e.message)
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
    val factoryId = renamerOfFactory.factoryId
    val keys = createKeysOfElements(factoryId, renamer)
    val elementKeys = renamer.elements.filter { renamer.getNewName(it) != null }.mapNotNull { keys[it] }
    val suggestedRenames = renamer.elements.mapNotNull { element ->
      keys[element]?.let { key -> renamer.getNewName(element)?.let { suggestedRename(key, element, it) } }
    }
    RelatedRenamesQuestion(factoryId, elementKeys, renamer.dialogDescription, suggestedRenames, renamer.isSelectedByDefault) { currentValues ->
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
 * Searches each element of [chosenRenames], then adds the ones that stay to [renamedSubjects] and prepares them. An element with an
 * [UnresolvableCollisionUsageInfo] usage keeps its name and is not prepared, as in `AutomaticRenamer.findUsages`. The rest is renamed.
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
  val withChosen = renamedSubjects.withElements(renamedSubjects.elements.plus(chosenRenames))
  var keptRenames = chosenRenames
  for (subject in chosenRenames.subjects()) {
    val owner = withChosen.findOwner(subject) ?: continue
    if (searches.findOrReuseUsages(subject, owner, withChosen.elements, request).any { it is UnresolvableCollisionUsageInfo }) {
      keptRenames = keptRenames.without(subject)
    }
  }
  return keptRenames.subjects().fold(chainBuilder.passValue(withChosen.withElements(renamedSubjects.elements.plus(keptRenames)))) { chain, subject ->
    chain.andThen { afterPrevious, current -> prepareSubject(afterPrevious, subject, current) }
  }
}

/**
 * Adds what every provider of [subject] renames with it to [renamedSubjects], as the legacy rename lets every processor of an element
 * add to the rename, see [ModPlanRenameProvider.prepare]. The owner of [subject] goes first, then every other provider, as
 * `allForElement` gives the legacy processors. A provider that does not add to the rename of [subject] passes. A subject with no owner
 * is not prepared. The new name of [subject] is the one in [renamedSubjects]. The engine finds the owner of each element that is added.
 */
internal fun prepareSubject(chainBuilder: ModPlanChainBuilder, subject: SymbolPointer, renamedSubjects: RenamedSubjects): ModPlanChain<RenamedSubjects> {
  val owner = renamedSubjects.findOwner(subject) ?: return chainBuilder.passValue(renamedSubjects)
  val providers = listOf(owner) + ModPlanRenameProvider.EP_NAME.extensionList.filter { it !== owner }
  return providers.fold(chainBuilder.passValue(renamedSubjects.elements)) { chain, provider ->
    chain.andThen { afterProvider, prepared ->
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
  val renamerIds = ModPlanRenameOptions.renamerIds(request.optionValues())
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
 */
private fun findElementsThatRenamersRenameWithChoice(
  request: ModPlanRequest,
  renamers: List<RenamerOfFactory>,
): ElementsForRename {
  if (renamers.isEmpty()) return ElementsForRename.EMPTY
  renamers.forEach { applyChoiceOfRelatedRenamesToRenamer(it, request.optionValues()) }
  var relatedRenames = ElementsForRename.EMPTY
  for (renamer in renamers.map { it.renamer }) {
    for (element in renamer.elements) {
      val newName = renamer.getNewName(element) ?: continue
      if (!ModPlanRefactoring.isInReadOnlyContainer(element)) {
        relatedRenames = relatedRenames.plus(ElementsForRename.of(SymbolPointer.of(element), newName))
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
  if (!options.has(ModPlanRenameOptions.RELATED_RENAMES)) return
  val chosenRenames = ModPlanRenameOptions.relatedRenames(options.get(ModPlanRenameOptions.RELATED_RENAMES))
  val renamer = renamerOfFactory.renamer
  val keys = createKeysOfElements(renamerOfFactory.factoryId, renamer)
  for (element in renamer.elements) {
    if (renamer.getNewName(element) == null) continue
    val key = keys[element] ?: continue
    val newName = chosenRenames[key]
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
 * @property location the location of the element, see [locationOf]
 */
private class SuggestedRename(val key: String, val oldName: String, val newName: String, val location: @Nls String?)

/** @return the rename of [element], whose key is [key], to [newName] for the fallback form of [RelatedRenamesQuestion] */
@RequiresReadLock
private fun suggestedRename(key: String, element: PsiElement, newName: String): SuggestedRename =
  SuggestedRename(key, (element as? PsiNamedElement)?.name.orEmpty(), newName, locationOf(element))

/**
 * @return the keys of the elements of [renamer] by the elements, see [ModPlanRenameOptions.keyOf]. An element whose key another element of
 * the renamer also has gets none, as one answer would overwrite the other. For example, two light accessors can give the offset of their field.
 */
@RequiresReadLock
private fun createKeysOfElements(factoryId: String, renamer: AutomaticRenamer): Map<PsiNamedElement, String> {
  val keys = renamer.elements.mapNotNull { element -> ModPlanRenameOptions.keyOf(factoryId, element)?.let { element to it } }
  val repeatedKeys = keys.groupingBy { it.second }.eachCount().filterValues { it > 1 }.keys
  return keys.filter { it.second !in repeatedKeys }.toMap()
}

/** @return the name of the file of [element] and the 1-based number of its line, or only the file name if the file has no document */
@RequiresReadLock
private fun locationOf(element: PsiElement): @Nls String? {
  val file = element.containingFile ?: return null
  val document = PsiDocumentManager.getInstance(file.project).getDocument(file) ?: return file.name
  val lineNumber = (document.getLineNumber(element.textOffset) + 1).toString()
  return RefactoringBundle.message("modplan.rename.related.rename.file.0.line.1", file.name, lineNumber)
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
 * @property elementKeys the keys of the elements that the renamer suggests a new name for
 * @property description the description of the dialog of the renamer, the label of the fallback form
 * @property suggestedRenames the suggested renames of the renamer, for the fallback form
 * @property selectedByDefault whether the fallback form starts with all [suggestedRenames] chosen, as [AutomaticRenamingDialog] does
 */
private class RelatedRenamesQuestion(
  private val factoryId: String,
  private val elementKeys: List<String>,
  private val description: @NlsContexts.Label String,
  private val suggestedRenames: List<SuggestedRename>,
  private val selectedByDefault: Boolean,
  private val findRenamer: (ModPlanOptionValues) -> AutomaticRenamer?,
) : ModPlanQuestion.Custom {
  override fun options(): List<ModPlanOption<*>> = listOf(ModPlanRenameOptions.RELATED_RENAMES)

  /** Answered if the answers decide about every element of the renamer, as another renamer answers the same option. */
  override fun isAnswered(currentValues: ModPlanOptionValues): Boolean {
    val answeredElementKeys = currentValues.answeredKeys(ModPlanRenameOptions.RELATED_RENAMES).map { it.substringBeforeLast('	') }
    return currentValues.has(ModPlanRenameOptions.RELATED_RENAMES) && answeredElementKeys.containsAll(elementKeys)
  }

  /**
   * A row for each suggested rename: a checkbox and an edit box of the new name. The chosen elements get the names of their edit boxes,
   * the others keep their names.
   */
  override fun fallback(): ModPlanQuestion.Form? {
    if (suggestedRenames.isEmpty()) return null
    val option = ModPlanRenameOptions.RELATED_RENAMES
    val rows = suggestedRenames.map { rename ->
      ModPlanQuestion.ValueRow(rename.key, RefactoringBundle.message("modplan.rename.related.rename.0.to", rename.oldName), rename.location)
    }
    val storage = object : ModPlanQuestion.Storage {
      override fun load(optionValues: ModPlanOptionValues): ModPlanOptionValues =
        suggestedRenames.fold(optionValues) { values, rename -> values.withValue(option, rename.key, selectedByDefault, rename.newName) }

      override fun store(answers: ModPlanOptionValues) {
      }
    }
    return ModPlanQuestion.Form.ofValueRows(option, description, rows, storage)
  }

  @RequiresEdt
  override fun ask(project: Project, currentValues: ModPlanOptionValues): ModPlanOptionValues {
    val renamer = runWithModalProgressBlocking(project, RefactoringBundle.message("rename.title")) {
      readAction { findRenamer(currentValues) }
    } ?: return currentValues
    val accepted = AutomaticRenamingDialog(project, renamer).showAndGet()
    val lines = runReadActionBlocking {
      val keys = createKeysOfElements(factoryId, renamer)
      renamer.elements.filter { it in keys }.mapNotNull {
        ModPlanRenameOptions.relatedRename(factoryId, it, if (accepted) renamer.getNewName(it).orEmpty() else "")
      }
    }
    val allLines = (currentValues.get(ModPlanRenameOptions.RELATED_RENAMES).lines().filter { it.isNotEmpty() } + lines).distinct()
    return currentValues.with(ModPlanRenameOptions.RELATED_RENAMES, allLines.joinToString("\n"))
  }
}
