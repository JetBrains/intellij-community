// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.refactoring.rename

import com.intellij.model.SymbolPointer
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Pass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import com.intellij.psi.search.SearchScope
import com.intellij.refactoring.listeners.RefactoringElementListener
import com.intellij.refactoring.modplan.ModPlanOption
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.ModPlanQuestion
import com.intellij.refactoring.rename.PsiElementRenameHandler
import com.intellij.refactoring.rename.RenameDialog
import com.intellij.refactoring.rename.RenameJavaMethodProcessor
import com.intellij.refactoring.rename.RenameProcessor
import com.intellij.refactoring.util.CommonRefactoringUtil
import com.intellij.usageView.UsageInfo
import com.intellij.util.SmartList
import com.intellij.util.concurrency.annotations.RequiresEdt
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.asJava.elements.KtLightElement
import org.jetbrains.kotlin.asJava.elements.KtLightMethod
import org.jetbrains.kotlin.asJava.namedUnwrappedElement
import org.jetbrains.kotlin.asJava.unwrapped
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.refactoring.KotlinCommonRefactoringSettings
import org.jetbrains.kotlin.idea.refactoring.conflicts.checkRedeclarationConflicts
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.idea.search.ExpectActualUtils
import org.jetbrains.kotlin.idea.search.KotlinSearchUsagesSupport
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.psiUtil.quoteIfNeeded

open class RenameKotlinFunctionProcessor : RenameKotlinPsiProcessor() {

    private val javaMethodProcessorInstance = RenameJavaMethodProcessor()

    override fun canProcessElement(element: PsiElement): Boolean {
        return element is KtNamedFunction || (element is KtLightMethod && element.kotlinOrigin is KtNamedFunction) || element is FunctionWithSupersWrapper
    }

    override fun isToSearchInComments(psiElement: PsiElement) = KotlinCommonRefactoringSettings.getInstance().RENAME_SEARCH_IN_COMMENTS_FOR_FUNCTION

    override fun setToSearchInComments(element: PsiElement, enabled: Boolean) {
        KotlinCommonRefactoringSettings.getInstance().RENAME_SEARCH_IN_COMMENTS_FOR_FUNCTION = enabled
    }

    override fun isToSearchForTextOccurrences(element: PsiElement) = KotlinCommonRefactoringSettings.getInstance().RENAME_SEARCH_FOR_TEXT_FOR_FUNCTION

    override fun setToSearchForTextOccurrences(element: PsiElement, enabled: Boolean) {
        KotlinCommonRefactoringSettings.getInstance().RENAME_SEARCH_FOR_TEXT_FOR_FUNCTION = enabled
    }

    private fun getJvmName(element: PsiElement): String? {
        return renameRefactoringSupport.getJvmName(element)
    }

    private fun processFoundReferences(
        element: PsiElement,
        allReferences: Collection<PsiReference>
    ): Collection<PsiReference> {
        return when {
            getJvmName(element) == null -> allReferences
            element is KtElement -> allReferences.filterIsInstance<KtReference>()
            element is KtLightElement<*, *> -> allReferences.filterNot { it is KtReference }
            else -> emptyList()
        }
    }

    override fun findCollisions(
        element: PsiElement,
        newName: String,
        allRenames: Map<out PsiElement, String>,
        result: MutableList<UsageInfo>
    ) {
        val declaration = element.unwrapped as? KtNamedFunction ?: return
        checkConflictsAndReplaceUsageInfos(element, allRenames, result)
        result += SmartList<UsageInfo>().also { collisions ->
          checkRedeclarationConflicts(declaration, newName, collisions)
          renameRefactoringSupport.checkUsagesRetargeting(declaration, newName, result, collisions)
        }
    }

    private class FunctionWithSupersWrapper(
        val originalDeclaration: KtNamedFunction,
        val supers: List<PsiElement>
    ) : KtLightElement<KtNamedFunction, KtNamedFunction>, PsiNamedElement by originalDeclaration {
        override val kotlinOrigin: KtNamedFunction get() = originalDeclaration
    }

    private fun substituteForExpectOrActual(element: PsiElement?) =
        (element?.namedUnwrappedElement as? KtNamedDeclaration)?.let { el ->
            underModalProgressIfOnEdt(el.project, KotlinBundle.message("progress.title.searching.for.expected.actual")) { ExpectActualUtils.liftToExpect(el) }
        }

    override fun substituteElementToRename(element: PsiElement, editor: Editor?): PsiElement? =
        substituteElementToRename(element, editor, askUser = true)

    /**
     * The element to rename instead of [element].
     *
     * For example, `Worker.run` overrides `Runner.run`. With `askUser` false, `renameBase` true gives `Runner.run`, and false gives
     * `Worker.run`. `Bar.oldName` of `class Bar : BaseOne, BaseTwo` gives a wrapper of both base declarations, so all three are renamed.
     *
     * @param askUser false answers the base-declaration question with [renameBase], and
     *                reports an error through the return value instead of a hint.
     *                [ModPlanKotlinFunctionRenameProvider] passes false.
     * @param renameBase the answer to the base-declaration question when [askUser] is false: false renames [element] alone
     */
    internal fun substituteElementToRename(element: PsiElement, editor: Editor?, askUser: Boolean, renameBase: Boolean = true): PsiElement? {
        substituteForExpectOrActual(element)?.let { return it }

        val deepestSuperMethods = runProcessWithProgressIfOnEdt(
            KotlinBundle.message("rename.searching.for.super.declaration"),
            element.project,
        ) {
            runReadAction {
                KotlinSearchUsagesSupport.SearchUtils.findDeepestSuperMethodsNoWrapping(element)
            }
        }

        val substitutedJavaElement = when {
            deepestSuperMethods.isEmpty() -> return element
            element is PsiMethod -> {
                RenameJavaMethodProcessor.substituteElementToRename(element, editor, askUser, renameBase)
            }
            else -> {
                val declaration = element.unwrapped as? KtNamedFunction ?: return element
                // With no user, the answer decides: yes chooses the base declarations, no the declaration alone.
                //   Worker.run, askUser false, renameBase true   -> [Runner.run]
                //   Worker.run, askUser false, renameBase false  -> [Worker.run]
                val chosenElements = if (askUser || renameBase) {
                    selectSuperMethods(declaration, deepestSuperMethods, askUser)
                } else {
                    listOf(declaration)
                }
                if (chosenElements.size > 1) FunctionWithSupersWrapper(declaration, chosenElements) else chosenElements.firstOrNull() ?: element
            }
        }

        if (substitutedJavaElement is KtLightMethod && element is KtDeclaration) {
            return substitutedJavaElement.kotlinOrigin as? KtNamedFunction
        }

        if (substitutedJavaElement == null) return element
        // canRename shows an error hint. A caller with no user reports the message itself.
        // A base declaration that the rename refuses is not the substitute: the element is renamed alone.
        val renamable = if (askUser) {
            canRename(element.project, editor, substitutedJavaElement)
        } else {
            PsiElementRenameHandler.getRenameErrorMessage(element.project, null, substitutedJavaElement) == null
        }
        return if (renamable) substitutedJavaElement else element
    }

    /**
     * Selects super methods that should be renamed.
     * It is expected that [deepestSuperMethods] is not empty.
     *
     * @param askUser false answers the question with [deepestSuperMethods].
     */
    protected open fun selectSuperMethods(
        declaration: KtNamedFunction,
        deepestSuperMethods: List<PsiElement>,
        askUser: Boolean = true,
    ): List<PsiElement> {
        return checkSuperMethods(declaration, deepestSuperMethods, askUser)
    }

    protected open fun canRename(
        project: Project,
        editor: Editor?,
        element: PsiElement
    ): Boolean = try {
        PsiElementRenameHandler.canRename(project, editor, element)
    } catch (_: CommonRefactoringUtil.RefactoringErrorHintException) {
        false
    }

    override fun substituteElementToRename(element: PsiElement, editor: Editor, renameCallback: Pass<in PsiElement>) {
        fun preprocessAndPass(substitutedJavaElement: PsiElement) {
            val elementToProcess = if (substitutedJavaElement is KtLightMethod && element is KtDeclaration) {
                substitutedJavaElement.kotlinOrigin as? KtNamedFunction
            } else {
                substitutedJavaElement
            }
            (elementToProcess as? FunctionWithSupersWrapper)?.supers?.forEach {
                if (!PsiElementRenameHandler.canRename(element.getProject(), editor, it)) return
            }
            if (!PsiElementRenameHandler.canRename(element.getProject(), editor, elementToProcess)) return
            renameCallback.accept(elementToProcess)
        }

        substituteForExpectOrActual(element)?.let { return preprocessAndPass(it) }

        val deepestSuperMethods = runProcessWithProgressSynchronously(
            KotlinBundle.message("rename.searching.for.super.declaration"),
            canBeCancelled = true,
            element.project
        ) {
            runReadAction {
                KotlinSearchUsagesSupport.SearchUtils.findDeepestSuperMethodsNoWrapping(element)
            }
        }

        when {
            deepestSuperMethods.isEmpty() -> preprocessAndPass(element)
            element is PsiMethod -> {
                javaMethodProcessorInstance.substituteElementToRename(element, editor, Pass.create(::preprocessAndPass))
            }
            else -> {
                val declaration = element as? KtNamedFunction ?: return
                checkSuperMethodsWithPopup(declaration, deepestSuperMethods.toList(), editor) { chosenElements ->
                    preprocessAndPass(if (chosenElements.size > 1) FunctionWithSupersWrapper(declaration, chosenElements) else chosenElements.firstOrNull() ?: element)
                }
            }
        }
    }

    override fun createRenameDialog(
        project: Project,
        element: PsiElement,
        nameSuggestionContext: PsiElement?,
        editor: Editor?
    ): RenameDialog {
        val elementForDialog = (element as? FunctionWithSupersWrapper)?.originalDeclaration ?: element
        return object : RenameDialog(project, elementForDialog, nameSuggestionContext, editor) {
            override fun createRenameProcessor(newName: String) =
                RenameProcessor(getProject(), element, newName, isSearchInComments, isSearchInNonJavaFiles)
        }
    }

    override fun prepareRenaming(element: PsiElement, newName: String, allRenames: MutableMap<PsiElement, String>, scope: SearchScope) {
        if (element is KtLightMethod && getJvmName(element) == null) {
            (element.kotlinOrigin as? KtNamedFunction)?.let { allRenames[it] = newName }
        }
        if (element is FunctionWithSupersWrapper) {
            allRenames.remove(element)
        }
        val namedFunction = element.unwrapped as? KtNamedFunction
        val originalName = namedFunction?.name ?: return
        val safeNewName = newName.quoteIfNeeded()
        for (declaration in ((element as? FunctionWithSupersWrapper)?.supers ?: listOf(element))) {
            val baseName = (declaration as? PsiNamedElement)?.name ?: originalName
            val newBaseName = if (renameRefactoringSupport.demangleInternalName(baseName) == originalName) {
                renameRefactoringSupport.mangleInternalName(
                    newName,
                    renameRefactoringSupport.getModuleNameSuffixForMangledName(baseName)!!
                )
            } else {
                newName
            }

            prepareOverrideRenaming(declaration, baseName, newBaseName.quoteIfNeeded(), safeNewName, allRenames)
        }

        ForeignUsagesRenameProcessor.prepareRenaming(element, newName, allRenames, scope)
    }

    override fun renameElement(element: PsiElement, newName: String, usages: Array<UsageInfo>, listener: RefactoringElementListener?) {
        val wasRequiredOverride = (element.unwrapped as? KtNamedFunction)?.let { renameRefactoringSupport.overridesNothing(it) } != true
        val simpleUsages = ArrayList<UsageInfo>(usages.size)
        val ambiguousImportUsages = SmartList<UsageInfo>()
        val simpleImportUsages = SmartList<UsageInfo>()
        ForeignUsagesRenameProcessor.processAll(element, newName, usages, fallbackHandler = { usage ->
            if (usage is LostDefaultValuesInOverridingFunctionUsageInfo) {
                usage.apply()
                return@processAll
            }

            when (usage.importState()) {
                ImportState.AMBIGUOUS -> ambiguousImportUsages += usage
                ImportState.SIMPLE -> simpleImportUsages += usage
                ImportState.NOT_IMPORT -> {
                    if (!renameMangledUsageIfPossible(usage, element, newName)) {
                        simpleUsages += usage
                    }
                }
            }
        })

        element.ambiguousImportUsages = ambiguousImportUsages

        val usagesToRename = if (simpleImportUsages.isEmpty()) simpleUsages else simpleImportUsages + simpleUsages
        renamePossiblyLightElement(element, newName, usagesToRename.toTypedArray(), listener)

        usages.forEach { (it as? KtResolvableCollisionUsageInfo)?.apply() }

        if (wasRequiredOverride) {
            (element.unwrapped as? KtNamedDeclaration)?.let {
                renameRefactoringSupport.dropOverrideKeywordIfNecessary(it)
            }
        }
    }

    override fun findReferences(
        element: PsiElement,
        searchScope: SearchScope,
        searchInCommentsAndStrings: Boolean
    ): Collection<PsiReference> {
        val references = super.findReferences(element, searchScope, searchInCommentsAndStrings)
        return processFoundReferences(element, references)
    }

}

/**
 * The rename on the ModPlan engine of the elements that [RenameKotlinFunctionProcessor] renames: a function and its light method. The
 * processor asks the question about the base declaration with a dialog, so this provider asks it as a ModPlan question.
 *
 * For example, the question for `Worker.run`, which overrides `Runner.run`, and what each answer renames:
 * ```
 * open class Runner { open fun run() {} }
 * class Worker : Runner() { override fun run() {} }   // rename Worker.run to execute
 * // the answer yes: Runner.run and Worker.run are renamed to execute
 * // the answer no: Worker.run is renamed alone, and it loses `override`
 * ```
 */
@ApiStatus.Internal
class ModPlanKotlinFunctionRenameProvider :
    ModPlanKotlinRenameProvider<RenameKotlinFunctionProcessor>(RenameKotlinFunctionProcessor()) {
    /**
     * As `substituteElementToRename` of the processor, with the answer to the base-declaration question instead of its dialog.
     */
    override fun substitute(element: PsiElement, answers: ModPlanOptionValues): PsiElement? =
        processor.substituteElementToRename(element, null, askUser = false, answers.get(ModPlanKotlinRenameOptions.RENAME_BASE_DECLARATION))

    /**
     * The base-declaration question with the dialog of the legacy rename; the chooser of the base provider is its fallback.
     */
    override fun createQuestionsBeforeSubstitute(subject: SymbolPointer, element: PsiElement): List<ModPlanQuestion> =
        super.createQuestionsBeforeSubstitute(subject, element).map { question ->
            @Suppress("UNCHECKED_CAST")
            if (question is ModPlanQuestion.Chooser<*>) {
                BaseFunctionQuestion(subject, question as ModPlanQuestion.Chooser<Boolean>)
            }
            else {
                question
            }
        }

    /**
     * The question "rename the base declarations instead?". Its answer is [ModPlanKotlinRenameOptions.RENAME_BASE_DECLARATION].
     *
     * For example, the dialog of `Worker.run`: the answer yes gives true, so `Runner.run` is renamed; the answer no, and a cancel of the
     * dialog, give false, so `Worker.run` is renamed alone.
     *
     * @property fallback the chooser for a client without the dialog of `substituteElementToRename`
     */
    private inner class BaseFunctionQuestion(
        private val subject: SymbolPointer,
        private val fallback: ModPlanQuestion.Chooser<Boolean>,
    ) : ModPlanQuestion.Custom {
        override fun options(): List<ModPlanOption<*>> = listOf(ModPlanKotlinRenameOptions.RENAME_BASE_DECLARATION)

        /** Shows the dialog of `substituteElementToRename`. A cancel of the dialog renames the function alone, as the legacy rename does. */
        @RequiresEdt
        override fun ask(project: Project, currentValues: ModPlanOptionValues): ModPlanOptionValues? {
            val element = subject.element() ?: return currentValues
            // The answer is whether the processor substituted the element.
            //   Worker.run, the dialog answered yes  -> substituted is Runner.run: true
            //   Worker.run, no or cancel             -> substituted is Worker.run: false
            val substituted = processor.substituteElementToRename(element, null, askUser = true) ?: return null
            return currentValues.with(ModPlanKotlinRenameOptions.RENAME_BASE_DECLARATION, substituted != element)
        }

        override fun fallback(): ModPlanQuestion.Chooser<Boolean> = fallback
    }
}
