// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.pullUp

import com.intellij.model.SymbolPointer
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.SmartPointerManager
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpOptions
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpProvider
import com.intellij.refactoring.modplan.ModPlanAnalysisResult
import com.intellij.refactoring.modplan.ModPlanChain
import com.intellij.refactoring.modplan.ModPlanChainBuilder
import com.intellij.refactoring.modplan.ModPlanConflicts
import com.intellij.refactoring.modplan.ModPlanEdit
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.ModPlanRequest
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.idea.refactoring.canRefactorElement
import org.jetbrains.kotlin.idea.refactoring.memberInfo.KotlinMemberInfo
import org.jetbrains.kotlin.idea.refactoring.memberInfo.KotlinMemberInfoStorage
import org.jetbrains.kotlin.idea.refactoring.memberInfo.lightElementForMemberInfo
import org.jetbrains.kotlin.idea.refactoring.pullUp.KotlinPullUpConflictSearcher
import org.jetbrains.kotlin.idea.refactoring.pullUp.KotlinPullUpQuestion
import org.jetbrains.kotlin.idea.refactoring.resolveAllSupertypes
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject

/**
 * The pull up of the members of a Kotlin class to a Kotlin class or a Java class on the ModPlan engine. [ModPlanKotlinPullUpAnalyzer] for
 * a Kotlin target and [ModPlanKotlinPullUpJavaAnalyzer] for a Java target take the decisions of `K2PullUpHelper` on the physical PSI.
 * For a Kotlin target, [writeKotlinPullUp] moves the members in the edit: it resolves the physical source and shortens in the target copy,
 * and it does not analyze the source copy. For a Java target, the analysis builds the text of each member on a scratch copy of the target
 * file, and the edit inserts the texts.
 *
 * The decisions that the legacy helper takes before the write: the target class, the members, the conflicts of
 * [KotlinPullUpConflictSearcher], the visibility, the `override` modifier, the clashing member of the target, the arguments of the super
 * constructor call, and the initializers of the moved properties.
 *
 * For example, `fun foo() = 1` goes from `class Child : Base()` to `Base`. The request holds `targetClass = Base` and the key of `foo`.
 * The edit adds a copy of `fun foo() = 1` to `Base` and deletes `foo` from `Child`.
 *
 * Differences from legacy (the ones of every provider are in [ModPlanPullUpProvider]):
 * - A moved property gives no dummy light field to the listeners, so a listener gets one `memberMoved` less.
 * - The usages of the static members are not in the preview. Legacy updates none of them for Kotlin either.
 * - A member gets the text of the source before the run. Only the arguments of the super constructor call follow the earlier members.
 * - A clash with a member that an earlier member of the same run moved to the target is not found.
 */
@ApiStatus.Experimental
internal class ModPlanKotlinPullUpProvider : ModPlanPullUpProvider {
    override fun isOwner(sourceClass: SymbolPointer): Boolean {
        val classOrObject = sourceClass.element() as? KtClassOrObject ?: return false
        return classOrObject.isPhysical && !classOrObject.containingKtFile.isCompiled
    }

    override fun hasTargetClass(sourceClass: SymbolPointer): Boolean {
        val classOrObject = sourceClass.element() as? KtClassOrObject ?: return false
        return classOrObject.resolveAllSupertypes().any { (it is KtClass || it is PsiClass) && it.canRefactorElement() }
    }

    /**
     * Asks the target class and the members in the dialog of the legacy flow, see [KotlinPullUpQuestion]. The options of the request
     * answer the question: then the engine does not ask it.
     */
    override fun prepare(chainBuilder: ModPlanChainBuilder, sourceClass: SymbolPointer): ModPlanChain<ModPlanPullUpProvider.Preparation> {
        val source = sourceClass.element() as? KtClassOrObject
            ?: return chainBuilder.passValue(ModPlanPullUpProvider.Preparation.refused(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE))
        return chainBuilder.ask(KotlinPullUpQuestion(source)) { answeredBuilder ->
            answeredBuilder.passValue(ModPlanPullUpProvider.Preparation.READY)
        }
    }

    override fun analyze(
        sourceClass: SymbolPointer,
        request: ModPlanRequest,
        ready: ModPlanPullUpProvider.Preparation.Ready,
    ): ModPlanPullUpProvider.Analysis {
        val source = sourceClass.element() as? KtClassOrObject
                     ?: return ModPlanPullUpProvider.Analysis.createRefusal(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE)
        val optionValues = request.optionValues()
        val target = findTargetClass(source, optionValues.get(ModPlanPullUpOptions.TARGET_CLASS))
                     ?: return ModPlanPullUpProvider.Analysis.createRefusal(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE)
        if (target !is KtClass && target !is PsiClass) {
            return ModPlanPullUpProvider.Analysis.createRefusal(ModPlanAnalysisResult.RefusedReason.NOT_SUPPORTED)
        }
        val infos = findMemberInfos(source, optionValues)
        if (infos.isEmpty()) {
            return ModPlanPullUpProvider.Analysis.createRefusal(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE)
        }

        val conflicts = ModPlanConflicts.builder().addBrokenConflicts(KotlinPullUpConflictSearcher.getInstance().collectConflicts(source, target, infos)).build()
        val analysis = when (target) {
            is KtClass -> ModPlanKotlinPullUpAnalyzer(source, target, infos).createAnalysis()
            else -> ModPlanKotlinPullUpJavaAnalyzer(source, target as PsiClass, infos).createAnalysis()
                    ?: return ModPlanPullUpProvider.Analysis.createRefusal(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE)
        }
        // The write of a Kotlin target resolves the physical members, so it keeps pointers to them. The engine writes nothing if one of
        // the elements is gone, so each pointer gives its element here.
        val pointers = analysis.elements.map { SmartPointerManager.createPointer(it) }
        val edit = ModPlanEdit.update(analysis.elements) { copies ->
            writeKotlinPullUp(copies, pointers.map { checkNotNull(it.element) }, analysis.write)
        }

        // The engine gets light members, because its events and its listeners take `PsiMember`s:
        // 1. `membersToMove` are the light members of the source before the write. A pointer to one of them can be empty after the
        //    write, so the engine reads them at the start of the write.
        // 2. The moved members are found after the write by their keys in the target: `fun foo()` of `Child` is found as `Base.foo`.
        //    A Java target gives none, as the legacy helper tells the listeners of none.
        val targetPointer = SmartPointerManager.createPointer(target)
        val movedMemberKeys = if (target is KtClass) ModPlanKotlinMovedMembers.createKeys(infos) else emptyList()
        val membersToMove: List<PsiMember> = infos.mapNotNull { lightElementForMemberInfo(it.member) }
        val events = ModPlanPullUpProvider.WriteEvents(
            (target as? KtClass)?.findPsiClass() ?: target,
            source.findPsiClass(),
            membersToMove,
        ) { ModPlanKotlinMovedMembers.findMembers(targetPointer.element, movedMemberKeys) }
        return ModPlanPullUpProvider.Analysis(ModPlanAnalysisResult.Found(listOf(edit), conflicts), emptyList(), events)
    }

    /**
     * @param target the qualified name of the target class, or its key if it has no qualified name
     * @return the base class of [source] that the legacy handler lists and that [target] names; null if there is none
     */
    private fun findTargetClass(source: KtClassOrObject, target: String): PsiNamedElement? {
        if (target.isEmpty()) return null
        return source.resolveAllSupertypes()
            .filter { (it is KtClass || it is PsiClass) && it.canRefactorElement() }
            .filterIsInstance<PsiNamedElement>()
            .firstOrNull { base ->
                val qualifiedName = (base as? KtClassOrObject)?.fqName?.asString() ?: (base as? PsiClass)?.qualifiedName
                target == qualifiedName || target == ModPlanPullUpOptions.createMemberKey(base)
            }
    }

    /**
     * For example, the answers `MEMBERS = foo /src/B.kt:3:9` and `ABSTRACT_MEMBERS = foo /src/B.kt:3:9` give the info of `foo` at line 3
     * of `B.kt`, checked and to abstract. A key of a member that is gone gives no member, and the analysis refuses the plan.
     *
     * @return the members of the keys of [ModPlanPullUpOptions.MEMBERS], in the order of the keys, as the dialog gives them to the
     * processor: checked, and to abstract if [ModPlanPullUpOptions.ABSTRACT_MEMBERS] names them; no member if a key names none
     */
    private fun findMemberInfos(source: KtClassOrObject, optionValues: ModPlanOptionValues): List<KotlinMemberInfo> {
        val candidatesByKey = HashMap<String, KotlinMemberInfo>()
        for (candidate in KotlinMemberInfoStorage(source).getClassMemberInfos(source)) {
            ModPlanPullUpOptions.createMemberKey(candidate.member)?.let { candidatesByKey[it] = candidate }
        }
        val abstractKeys = optionValues.chosenKeys(ModPlanPullUpOptions.ABSTRACT_MEMBERS)
        val chosen = ArrayList<KotlinMemberInfo>()
        for (key in optionValues.chosenKeys(ModPlanPullUpOptions.MEMBERS)) {
            val info = candidatesByKey[key] ?: return emptyList()
            info.isChecked = true
            info.isToAbstract = key in abstractKeys
            chosen += info
        }
        return chosen
    }
}
