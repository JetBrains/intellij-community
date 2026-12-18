// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.refactoring.pullUp

import com.intellij.codeInspection.options.OptPane
import com.intellij.codeInspection.options.OptRegularComponent
import com.intellij.model.SymbolPointer
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiNamedElement
import com.intellij.refactoring.RefactoringBundle
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpOptions
import com.intellij.refactoring.modplan.ModPlanOption
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.ModPlanQuestion
import com.intellij.refactoring.modplan.ModPlanRefactoring
import com.intellij.usageView.UsageViewUtil
import com.intellij.util.concurrency.annotations.RequiresEdt
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import org.jetbrains.kotlin.idea.refactoring.isInterfaceClass
import org.jetbrains.kotlin.idea.refactoring.memberInfo.KotlinMemberInfo
import org.jetbrains.kotlin.idea.refactoring.memberInfo.KotlinMemberInfoStorage
import org.jetbrains.kotlin.idea.refactoring.memberInfo.qualifiedClassNameForRendering
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty

/**
 * The question of the interactive Kotlin pull up: the target class and the members. It shows the dialog of the legacy flow,
 * [KotlinPullUpDialog], and its answers are the options [ModPlanPullUpOptions.TARGET_CLASS], [ModPlanPullUpOptions.MEMBERS],
 * [ModPlanPullUpOptions.ABSTRACT_MEMBERS] and [ModPlanRefactoring.PREVIEW]. The members that the dialog starts with selected are the keys
 * in [ModPlanPullUpOptions.PRESELECTED_MEMBERS]; the option does not answer the question.
 *
 * The question keeps only a pointer to the source class. [fallback] builds the form from it when a product without the dialog asks the
 * question, so an answered request does not read the members and the base classes.
 *
 * For example, the question of `class B : A()` with `fun foo()` at the caret shows the dialog with `A` as the target and `foo` checked.
 * The answers of OK are `targetClass = A` and the key of `foo` in `members`.
 */
@ApiStatus.Internal
class KotlinPullUpQuestion(sourceClass: KtClassOrObject) : ModPlanQuestion.Custom {
    private val sourceClass: SymbolPointer = SymbolPointer.of(sourceClass)

    override fun options(): List<ModPlanOption<*>> =
        listOf(ModPlanPullUpOptions.TARGET_CLASS, ModPlanPullUpOptions.MEMBERS, ModPlanPullUpOptions.ABSTRACT_MEMBERS, ModPlanRefactoring.PREVIEW)

    /** The abstract members and the preview have a default, so the target class and the members answer the question. */
    override fun isAnswered(currentValues: ModPlanOptionValues): Boolean =
        currentValues.has(ModPlanPullUpOptions.TARGET_CLASS) && currentValues.has(ModPlanPullUpOptions.MEMBERS)

    /** The base classes and the members are read in the background under a modal progress, so the EDT does no analysis for them. */
    @RequiresEdt
    override fun ask(project: Project, currentValues: ModPlanOptionValues): ModPlanOptionValues? {
        val source = sourceClass.element() as? KtClassOrObject ?: return null
        val storage = KotlinMemberInfoStorage(source)
        val (superClasses, infos) = runWithModalProgressBlocking(project, PULL_MEMBERS_UP) {
            readAction {
                val superClasses = findPullUpSuperClasses(source)
                val infos = storage.getClassMemberInfos(source)
                if (superClasses.any { it is PsiClass }) {
                    for (info in infos.filterIsInstance<KotlinMemberInfo.Declaration>()) {
                        info.javaLiteralInitializerText
                        info.hasJavaGetter
                    }
                }
                superClasses to infos
            }
        }
        if (superClasses.isEmpty()) return null
        val preselectedKeys = currentValues.get(ModPlanPullUpOptions.PRESELECTED_MEMBERS).lines().toSet()
        for (info in infos) {
            if (ModPlanPullUpOptions.createMemberKey(info.member) in preselectedKeys) info.isChecked = true
        }
        val dialog = AnswerDialog(project, source, superClasses, storage)
        if (!dialog.showAndGet()) return null
        return dialog.createAnswers(currentValues)
    }

    /**
     * The base classes in a dropdown, and a checkbox for each member. The checkbox of a member that can become abstract holds the checkbox
     * "Make abstract". The form starts as the dialog does: the nearest base class that is no interface, and the members at the caret.
     *
     * The form lists only the members that a target class can take, see [findPullUpRejectReason]. With one target class, it lists only the
     * members that this class takes. With several, its validator shows why the chosen target class cannot take a chosen member, as the
     * dialog disables that member.
     *
     * For example, the caret on `bar` of `class A : Mid() { fun foo() {}; fun bar(a: Int) {} }` gives the dropdown with `Mid`, the
     * checkboxes of `foo` and `bar` with `bar` chosen, and a "Make abstract" checkbox under each of them.
     *
     * The engine builds the form while it builds the command, in a background read action, so the form reads the members off the EDT.
     */
    override fun fallback(): ModPlanQuestion.Form? = (sourceClass.element() as? KtClassOrObject)?.let(::createFallback)

    /**
     * The legacy dialog. OK and Preview close it as before, but the dialog only keeps the answers: the conflicts check and the run come
     * after the question, in the flow.
     */
    private class AnswerDialog(
        project: Project,
        sourceClass: KtClassOrObject,
        superClasses: List<PsiNamedElement>,
        storage: KotlinMemberInfoStorage,
    ) : KotlinPullUpDialog(project, sourceClass, superClasses, storage) {
        private var isPreviewRequested = false

        override fun doAction() {
            isPreviewRequested = isPreviewUsages
            close(OK_EXIT_CODE)
        }

        fun createAnswers(currentValues: ModPlanOptionValues): ModPlanOptionValues? {
            val targetClass = superClass ?: return null
            val answers = createAnswers(currentValues, targetClass, selectedMemberInfos) ?: return null
            return answers.with(ModPlanRefactoring.PREVIEW, isPreviewRequested)
        }
    }

    companion object {
        /** @return the value of [ModPlanPullUpOptions.TARGET_CLASS] for [targetClass]: its qualified name, else its key */
        fun createTargetValue(targetClass: PsiNamedElement): String? =
            (targetClass as? KtClassOrObject)?.fqName?.asString()
            ?: (targetClass as? PsiClass)?.qualifiedName
            ?: ModPlanPullUpOptions.createMemberKey(targetClass)

        /**
         * @param infos the members to pull up, with [KotlinMemberInfo.isToAbstract] for the ones to make abstract
         * @return [answers] with the target class, the members and the abstract members; null if the target class or a member has no key
         */
        fun createAnswers(
            answers: ModPlanOptionValues,
            targetClass: PsiNamedElement,
            infos: Collection<KotlinMemberInfo>,
        ): ModPlanOptionValues? {
            val target = createTargetValue(targetClass) ?: return null
            val members = ArrayList<String>()
            val abstractMembers = ArrayList<String>()
            for (info in infos) {
                val key = ModPlanPullUpOptions.createMemberKey(info.member) ?: return null
                members += key
                if (info.isToAbstract) abstractMembers += key
            }
            return answers
                .with(ModPlanPullUpOptions.TARGET_CLASS, target)
                .with(ModPlanPullUpOptions.MEMBERS, members.joinToString("\n"))
                .with(ModPlanPullUpOptions.ABSTRACT_MEMBERS, abstractMembers.joinToString("\n"))
        }

        private fun createFallback(sourceClass: KtClassOrObject): ModPlanQuestion.Form? {
            val superClasses = findPullUpSuperClasses(sourceClass)
            val targets = superClasses.mapNotNull { superClass ->
                createTargetValue(superClass)?.let { superClass to OptPane.option(it, superClass.qualifiedClassNameForRendering()) }
            }
            if (targets.isEmpty()) return null
            @Suppress("DialogTitleCapitalization")
            val abstractLabel = RefactoringBundle.message("make.abstract")
            val memberKeys = ArrayList<String>()
            val memberCheckboxes = ArrayList<OptRegularComponent>()
            val keyCheckboxes = ArrayList<ModPlanQuestion.KeyCheckbox>()
            // The reason why a target class cannot take a member, by the target value and the member key.
            val rejectReasonsByTarget = HashMap<String, LinkedHashMap<String, String>>()
            var hasAbstractCheckbox = false
            val storage = KotlinMemberInfoStorage(sourceClass)
            for (info in storage.getClassMemberInfos(sourceClass)) {
                val key = ModPlanPullUpOptions.createMemberKey(info.member) ?: continue
                var isTakenByAnyTarget = false
                for ((targetClass, target) in targets) {
                    val reason = findPullUpRejectReason(info, sourceClass, targetClass, storage)
                    if (reason == null) {
                        isTakenByAnyTarget = true
                    }
                    else {
                        rejectReasonsByTarget.getOrPut(target.key()) { LinkedHashMap() }[key] = reason
                    }
                }
                if (!isTakenByAnyTarget) continue
                memberKeys += key
                val children = ArrayList<OptRegularComponent>()
                if (canBeAbstractInFallback(info) && targets.any { (targetClass, _) -> canBeAbstractIn(info, sourceClass, targetClass) }) {
                    children += ModPlanQuestion.Form.keyCheckbox(keyCheckboxes, ModPlanPullUpOptions.ABSTRACT_MEMBERS, key, abstractLabel)
                    hasAbstractCheckbox = true
                }
                @Suppress("HardCodedStringLiteral")
                val label = info.displayName
                memberCheckboxes += ModPlanQuestion.Form.keyCheckbox(keyCheckboxes, ModPlanPullUpOptions.MEMBERS, key, label, *children.toTypedArray())
            }
            if (memberKeys.isEmpty()) return null

            val options = arrayListOf<ModPlanOption<*>>(ModPlanPullUpOptions.TARGET_CLASS, ModPlanPullUpOptions.MEMBERS)
            val controls = ArrayList<OptRegularComponent>()
            controls += OptPane.dropdown(
                ModPlanPullUpOptions.TARGET_CLASS.id,
                RefactoringBundle.message("pull.up.members.to", UsageViewUtil.getLongName(sourceClass)),
                *targets.map { it.second }.toTypedArray(),
            )
            controls += OptPane.group(RefactoringBundle.message("members.to.be.pulled.up"), *memberCheckboxes.toTypedArray())
            if (hasAbstractCheckbox) {
                options += ModPlanPullUpOptions.ABSTRACT_MEMBERS
            }

            // The dialog starts with the nearest base class that is no interface: `class B : I, A()` starts with `A`, not `I`.
            val nearestTarget = (superClasses.firstOrNull { !it.isInterfaceClass() } ?: superClasses.first()).let(::createTargetValue)
            val targetKeys = targets.map { it.second.key() }
            val startTarget = nearestTarget?.takeIf { it in targetKeys } ?: targetKeys.first()
            val form = ModPlanQuestion.Form(
                OptPane.pane(*controls.toTypedArray()), options, StartValues(startTarget, targetKeys, memberKeys), keyCheckboxes,
            )
            if (rejectReasonsByTarget.isEmpty()) return form
            return form.withValidator(ModPlanQuestion.Validator(ModPlanPullUpOptions.TARGET_CLASS.id) { answers ->
                findRejectMessage(rejectReasonsByTarget, answers)
            })
        }

        /**
         * @param rejectReasonsByTarget the reason why a target class cannot take a member, by the target value and the member key
         * @return the reasons why the chosen target class cannot take the chosen members, in the order of the members; null if it takes
         * them all
         */
        private fun findRejectMessage(rejectReasonsByTarget: Map<String, Map<String, String>>, answers: ModPlanOptionValues): @Nls String? {
            val rejectReasons = rejectReasonsByTarget[answers.get(ModPlanPullUpOptions.TARGET_CLASS)] ?: return null
            val chosenKeys = answers.chosenKeys(ModPlanPullUpOptions.MEMBERS)
            val messages = rejectReasons.filterKeys { it in chosenKeys }.values
            @Suppress("HardCodedStringLiteral")
            return if (messages.isEmpty()) {
                null
            }
            else {
                messages.joinToString(" ")
            }
        }

        /**
         * A function, a property or a constructor property that is not abstract already, and no companion member. For example,
         * `fun foo() = 1` and `val x = 1` can be abstract, and `abstract fun bar()`, `lateinit var s: String` and a nested class cannot.
         */
        private fun canBeAbstractInFallback(info: KotlinMemberInfo): Boolean {
            val member = info.member as? KtNamedDeclaration ?: return false
            if (member !is KtNamedFunction && member !is KtProperty && member !is KtParameter) return false
            return !info.isCompanionMember &&
                   !member.hasModifier(KtTokens.ABSTRACT_KEYWORD) &&
                   !member.hasModifier(KtTokens.INLINE_KEYWORD) &&
                   !member.hasModifier(KtTokens.EXTERNAL_KEYWORD) &&
                   !member.hasModifier(KtTokens.LATEINIT_KEYWORD)
        }

    }

    /**
     * The start values of the fallback form: the same as the start state of the dialog. A value that the request has already wins, except
     * a target class that the dropdown does not have. For example, a request with `PRESELECTED_MEMBERS = bar /src/A.kt:7:9` starts with
     * all members listed and only `bar` chosen.
     *
     * @param target the target class that the form starts with, one of [targets]
     * @param targets the target classes of the dropdown
     */
    private class StartValues(
        private val target: String,
        private val targets: List<String>,
        private val memberKeys: List<String>,
    ) : ModPlanQuestion.Storage {
        override fun load(optionValues: ModPlanOptionValues): ModPlanOptionValues {
            var values = optionValues
            if (values.get(ModPlanPullUpOptions.TARGET_CLASS) !in targets) {
                values = values.with(ModPlanPullUpOptions.TARGET_CLASS, target)
            }
            if (!values.has(ModPlanPullUpOptions.MEMBERS)) {
                val preselectedKeys = values.get(ModPlanPullUpOptions.PRESELECTED_MEMBERS).lines()
                values = values.withChosenKeys(ModPlanPullUpOptions.MEMBERS, memberKeys, memberKeys.filter { it in preselectedKeys })
            }
            return values
        }

        override fun store(answers: ModPlanOptionValues) = Unit
    }
}
