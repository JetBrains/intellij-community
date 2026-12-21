// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.changeSignature

import com.intellij.openapi.util.Ref
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.refactoring.changeSignature.JavaChangeSignatureUsageProcessor
import com.intellij.refactoring.changeSignature.MethodCallUsageInfo
import com.intellij.refactoring.changeSignature.OverriderUsageInfo
import com.intellij.refactoring.util.CommonRefactoringUtil
import com.intellij.usageView.UsageInfo
import com.intellij.util.containers.MultiMap
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.expressions.returnType
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderer
import org.jetbrains.kotlin.analysis.api.rendering.renderToString
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.containingSymbol
import org.jetbrains.kotlin.analysis.api.symbols.receiverType
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.isMarkedNullable
import org.jetbrains.kotlin.analysis.api.types.defaultType
import org.jetbrains.kotlin.analysis.api.types.semanticallyEquals
import org.jetbrains.kotlin.analysis.api.types.type
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.usages.CallableReferenceFix
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.usages.KotlinByConventionCallUsage
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.usages.KotlinCallableReferenceUsage
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.usages.KotlinChangeSignatureConflictingUsageInfo
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.usages.KotlinFunctionCallUsage
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.usages.KotlinImplicitThisToParameterUsage
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.usages.KotlinOverrideUsageInfo
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.usages.KotlinParameterUsage
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.usages.KotlinPropertyCallUsage
import org.jetbrains.kotlin.idea.refactoring.changeSignature.KotlinValVar
import org.jetbrains.kotlin.idea.refactoring.conflicts.checkNewPropertyConflicts
import org.jetbrains.kotlin.idea.refactoring.conflicts.checkRedeclarationConflicts
import org.jetbrains.kotlin.idea.refactoring.conflicts.registerAlreadyDeclaredConflict
import org.jetbrains.kotlin.idea.refactoring.conflicts.registerRetargetJobOnPotentialCandidates
import org.jetbrains.kotlin.idea.refactoring.rename.BasicUnresolvableCollisionUsageInfo
import org.jetbrains.kotlin.idea.util.renderToStringIfPresent
import org.jetbrains.kotlin.idea.util.withQualifiedNames
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtSafeQualifiedExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtValueArgumentName
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedExpressionForSelector
import org.jetbrains.kotlin.psi.psiUtil.isFromCompanionBlock
import kotlin.math.max

class KotlinChangeSignatureConflictSearcher(
    private val originalInfo: KotlinChangeInfo,
    private val refUsages: Ref<Array<UsageInfo>>
) {
    private val result = MultiMap<PsiElement, String>()

    fun findConflicts(): MultiMap<PsiElement, String> {
        val function = originalInfo.method
        if (function !is KtCallableDeclaration) return result
        if (originalInfo.isNameChanged || originalInfo.isParameterSetOrOrderChanged || originalInfo.isParameterTypesChanged) {
            val unresolvableCollisions = mutableListOf<UsageInfo>()
            val nameOnlyChange = originalInfo.isNameChanged &&
                    !originalInfo.isParameterSetOrOrderChanged &&
                    !originalInfo.isReturnTypeChanged &&
                    !originalInfo.isReceiverTypeChanged() &&
                    originalInfo.newParameters.all {
                        !it.isNewParameter && it.name == it.oldName && it.currentType.text == it.originalType.text
                    }
            if (nameOnlyChange) {
                checkRedeclarationConflicts(function, originalInfo.newName, unresolvableCollisions)
            }
            else {
                analyze(function) {
                    registerRetargetJobOnPotentialCandidates(function, originalInfo.newName, {
                        filterCandidates(function, it)
                    }) { candidate ->
                        val classContainer = if (function.isFromCompanionBlock && (candidate as? KaCallableSymbol)?.receiverType != null) {
                            function.containingClassOrObject
                        } else null
                        if (classContainer != null) {
                            registerAlreadyDeclaredConflict(candidate, classContainer, unresolvableCollisions)
                        } else {
                            registerAlreadyDeclaredConflict(candidate, unresolvableCollisions)
                        }
                    }
                }
            }
            for (info in unresolvableCollisions) {
                when (info) {
                    is BasicUnresolvableCollisionUsageInfo -> {
                        result.putValue(info.element, info.description)
                    }
                }
            }
        }


        val parametersToRemove = originalInfo.parametersToRemove
        if (originalInfo.checkUsedParameters) {
            checkParametersToDelete(function, originalInfo)
        }

        for (parameter in originalInfo.getNonReceiverParameters()) {
            val parameterName = parameter.name
            if (parameter.oldName != parameterName || parameter.isNewParameter) {
                val unresolvableCollisions = mutableListOf<UsageInfo>()
                val ktParameter = when {
                    parameter.isNewParameter -> null
                    parameter.wasContextParameter -> function.contextParameters.getOrNull(parameter.oldIndex)
                    originalInfo.oldReceiverInfo != null && parameter.oldIndex == 0 -> null // it's a former receiver
                    else -> function.valueParameters[max(0, parameter.oldIndex - if (function.receiverTypeReference != null) 1 else 0)]
                }
                if (ktParameter != null) {
                    checkRedeclarationConflicts(ktParameter, parameterName, unresolvableCollisions)
                }
                else {
                    if (originalInfo.getNonReceiverParameters().any { it != parameter && it.name == parameterName }) {
                        result.putValue(function, KotlinBundle.message("text.duplicating.parameter", parameterName))
                    }
                }

                if (function is KtConstructor<*> && parameter.valOrVar != KotlinValVar.None && !(ktParameter != null && ktParameter.hasValOrVar())) {

                    val containingClass = function.containingClassOrObject
                    if (containingClass != null) {
                        checkNewPropertyConflicts(containingClass, parameterName, unresolvableCollisions)
                    }
                }
                for (info in unresolvableCollisions) {
                    when (info) {
                        is BasicUnresolvableCollisionUsageInfo -> {
                            result.putValue(info.element, info.description)
                        }
                    }
                }
            }
        }

        val newReceiverInfo = originalInfo.receiverParameterInfo
        val originalReceiverInfo = originalInfo.methodDescriptor.receiver
        if (function.isFromCompanionBlock && newReceiverInfo != null) {
            result.putValue(function, KotlinBundle.message("change.signature.conflict.text.companion.block.function.cannot.have.receiver"))
        }
        if (function.hasModifier(KtTokens.COMPANION_KEYWORD)) {
            if (newReceiverInfo == null) {
                val receiverBecomesParameter =
                    originalReceiverInfo != null && originalReceiverInfo in originalInfo.getNonReceiverParameters()
                if (receiverBecomesParameter) {
                    result.putValue(function, KotlinBundle.message("change.signature.conflict.text.companion.extension.must.have.receiver"))
                }
            } else {
                fun hasCompanionExtensionRelevantUsages() = refUsages.get().any { usage ->
                    when (usage) {
                        is KotlinParameterUsage -> usage.parameterInfo == newReceiverInfo || usage.parameterInfo == originalReceiverInfo
                        is KotlinImplicitThisToParameterUsage -> usage.parameterInfo == originalReceiverInfo
                        is KotlinFunctionCallUsage, is KotlinPropertyCallUsage, is KotlinByConventionCallUsage,
                        is KotlinCallableReferenceUsage, is MethodCallUsageInfo, is KotlinOverrideUsageInfo, is OverriderUsageInfo -> true

                        else -> false
                    }
                }

                val originalReceiverType = originalReceiverInfo?.originalType?.text
                val newReceiverType = newReceiverInfo.currentType.text
                if (originalReceiverInfo != null && newReceiverInfo.oldIndex != originalReceiverInfo.oldIndex || newReceiverInfo.wasContextParameter) {
                    if (hasCompanionExtensionRelevantUsages()) {
                        result.putValue(function, KotlinBundle.message("change.signature.conflict.text.companion.extension.cannot.replace.receiver"))
                    }
                } else {
                    if (originalReceiverType != null && newReceiverType != null &&
                        !areTypesTheSame(originalReceiverType, newReceiverType, function) &&
                        hasCompanionExtensionRelevantUsages()
                    ) {
                        result.putValue(function, KotlinBundle.message("change.signature.conflict.text.companion.extension.changed.receiver.type"))
                    }
                }
                if (newReceiverType != null) {
                    val typeFragment = KtPsiFactory(function.project).createTypeCodeFragment(newReceiverType, function)
                    val isNullable = analyze(typeFragment) {
                        typeFragment.getContentElement()?.type?.isMarkedNullable == true
                    }
                    if (isNullable) {
                        result.putValue(function, KotlinBundle.message("change.signature.conflict.text.companion.extension.nullable.receiver"))
                    }
                }
            }
        }
        if (newReceiverInfo != originalReceiverInfo) {
            if (function.receiverTypeReference == null && newReceiverInfo != null && newReceiverInfo.isNewParameter) {
                val usages = mutableListOf<UsageInfo>()
                KotlinChangeSignatureUsageSearcher.findReceiverReferences(function, usages, originalInfo)
                usages.filterIsInstance<KotlinChangeSignatureConflictingUsageInfo>().forEach { result.putValue(it.element, it.conflictMessage) }
            }
            findInternalExplicitReceiverConflicts(function, refUsages.get(), originalReceiverInfo)
            findReceiverToParameterInSafeCallsConflicts(refUsages.get())
        }


        val usageInfos = refUsages.get()
        val hasDefaultParameter = originalInfo.newParameters.any { it.defaultValueAsDefaultParameter || it.defaultValueForCall != null }
        for (usageInfo in usageInfos) {
            when (usageInfo) {
                is KotlinOverrideUsageInfo -> {
                    if (originalInfo.checkUsedParameters) {
                        checkParametersToDelete(usageInfo.element as KtCallableDeclaration, originalInfo)
                    }
                }
                is OverriderUsageInfo -> {
                    JavaChangeSignatureUsageProcessor.ConflictSearcher.checkParametersToDelete(usageInfo.overridingMethod, parametersToRemove, result)
                }
                is MethodCallUsageInfo -> {
                    val conflictMessage = when {
                        hasDefaultParameter -> KotlinBundle.message("change.signature.conflict.text.kotlin.default.value.in.non.kotlin.files")
                        else -> continue
                    }

                    result.putValue(usageInfo.element, conflictMessage)
                }
                is KotlinCallableReferenceUsage -> {
                    val fix = usageInfo.fix
                    if (fix is CallableReferenceFix.Conflict) {
                        usageInfo.element?.let { result.putValue(it, fix.message) }
                    }
                }
            }
        }
        return result
    }

    context(_: KaSession)
    private fun filterCandidates(
        function: KtCallableDeclaration,
        candidateSymbol: KaDeclarationSymbol
    ): Boolean {
        val functionSymbol = function.symbol as? KaCallableSymbol ?: return false

        if (!(candidateSymbol is KaPropertySymbol && functionSymbol is KaPropertySymbol ||
                    candidateSymbol is KaFunctionSymbol && functionSymbol is KaFunctionSymbol)) return false

        if (functionSymbol.isCompanion != candidateSymbol.isCompanion) return false
        if (((candidateSymbol.containingSymbol as? KaClassSymbol)?.classKind == KaClassKind.COMPANION_OBJECT) !=
                ((functionSymbol.containingSymbol as? KaClassSymbol)?.classKind == KaClassKind.COMPANION_OBJECT)) return false

        val functionClass = functionSymbol.containingSymbol as? KaClassSymbol
        val candidateClass = candidateSymbol.containingSymbol as? KaClassSymbol
        val includeClassReceiver = functionClass == null || candidateClass == null
        val newReceiverTypes = buildList {
            if (includeClassReceiver) {
                KaRenderer.withQualifiedNames.renderToStringIfPresent(functionClass?.defaultType)?.let(::add)
            }
            originalInfo.receiverParameterInfo?.currentType?.text?.let(::add)
        }
        val candidateReceiverTypes = buildList {
            if (includeClassReceiver) {
                KaRenderer.withQualifiedNames.renderToStringIfPresent(candidateClass?.defaultType)?.let(::add)
            }
            KaRenderer.withQualifiedNames.renderToStringIfPresent(candidateSymbol.receiverType)?.let(::add)
        }
        if (newReceiverTypes.size != candidateReceiverTypes.size) return false
        if (!newReceiverTypes.zip(candidateReceiverTypes).all { (newType, candidateType) ->
                areTypesTheSame(newType, candidateType, function)
            }) return false

        // Check if context parameters match
        val functionContextParameters = functionSymbol.contextParameters
        val candidateContextParameters = candidateSymbol.contextParameters
        if (functionContextParameters.size != candidateContextParameters.size) return false
        if (!functionContextParameters.zip(candidateContextParameters)
                .all { (functionParameter, candidateParameter) -> functionParameter.returnType.semanticallyEquals(candidateParameter.returnType) }
        ) return false

        if (candidateSymbol is KaPropertySymbol) return true
        val functionCandidate = candidateSymbol as? KaFunctionSymbol ?: return false

        // Check if parameters' types match
        val newParameterTypeTexts = originalInfo.getNonReceiverParameters().mapNotNull { it.currentType.text }
        val candidateParameterTypeTexts =
            functionCandidate.valueParameters.map { KaRenderer.withQualifiedNames.renderToString(it.returnType) }
        if (newParameterTypeTexts.size != candidateParameterTypeTexts.size) return false
        if (!newParameterTypeTexts.zip(candidateParameterTypeTexts)
                .all { (newTypeText, candidateTypeText) -> areTypesTheSame(newTypeText, candidateTypeText, function) }
        ) return false

        return true
    }

    private fun areTypesTheSame(type1: String, type2: String, context: KtElement): Boolean {
        val function =
            KtPsiFactory(context.project).createExpressionCodeFragment("fun m(a: $type1, b: $type2) {})", context)
                .getContentElement() as KtFunction
        return analyze(function) {
            val valueParameters = function.valueParameters
            val kaType1 = valueParameters[0].returnType
            val kaType2 = valueParameters[1].returnType
            kaType1.semanticallyEquals(kaType2)
        }
    }

    private fun checkParametersToDelete(
        callableDeclaration: KtCallableDeclaration,
        changeInfo: KotlinChangeInfo,
    ) {
        val toRemove = changeInfo.parametersToRemove
        val valueParameters = callableDeclaration.valueParameters
        val hasReceiver = callableDeclaration.receiverTypeReference != null
        if (hasReceiver && toRemove[0]) {
            val usages = mutableListOf<UsageInfo>()
            KotlinChangeSignatureUsageSearcher.findReceiverReferences(callableDeclaration, usages, originalInfo)
            if (usages.isNotEmpty()) {
                result.putValue(
                    callableDeclaration.receiverTypeReference,
                    KotlinBundle.message("parameter.used.in.declaration.body.warning", KotlinBundle.message("text.receiver")),
                )
            }
        }

        for ((i, parameter) in valueParameters.withIndex()) {
            val index = (if (hasReceiver) 1 else 0) + i
            if (toRemove[index]) {
                registerConflictIfUsed(parameter)
            }
        }

        val oldContextParameters = callableDeclaration.contextParameters
        if (oldContextParameters.isNotEmpty()) {
            val usedIndexes = changeInfo.newParameters.filter { it.wasContextParameter }.map { it.oldIndex }
            oldContextParameters.withIndex().filter { it.index !in usedIndexes }.forEach {
                registerConflictIfUsed(it.value)
                // t o d o search implicit usages
            }
        }
    }

    private fun findInternalExplicitReceiverConflicts(
        function: KtCallableDeclaration,
        usages: Array<UsageInfo>,
        originalReceiverInfo: KotlinParameterInfo?
    ) {
        if (originalReceiverInfo != null) return

        val isObjectFunction = function.containingClassOrObject is KtObjectDeclaration

        loop@ for (usageInfo in usages) {
            if (!(usageInfo is KotlinFunctionCallUsage || usageInfo is KotlinPropertyCallUsage || usageInfo is KotlinByConventionCallUsage)) continue
            if (usageInfo is KotlinFunctionCallUsage && usageInfo.canPreserveExplicitDispatchReceiver(originalInfo)) continue

            val callElement = usageInfo.element as? KtElement ?: continue

            val parent = callElement.parent

            val elementToReport = when {
                usageInfo is KotlinByConventionCallUsage -> callElement
                parent is KtQualifiedExpression && parent.selectorExpression === callElement && !isObjectFunction -> parent
                else -> continue@loop
            }

            val message = KotlinBundle.message(
                "text.explicit.receiver.is.already.present.in.call.element.0",
                CommonRefactoringUtil.htmlEmphasize(elementToReport.text)
            )
            result.putValue(callElement, message)
        }
    }

    private fun findReceiverToParameterInSafeCallsConflicts(
        usages: Array<UsageInfo>
    ) {
        val originalReceiverInfo = originalInfo.methodDescriptor.receiver
        if (originalReceiverInfo == null || originalReceiverInfo !in originalInfo.getNonReceiverParameters()) return

        for (usageInfo in usages) {
            if (usageInfo !is KotlinPropertyCallUsage) continue

            val callElement = usageInfo.element as? KtElement ?: continue
            val qualifiedExpression = callElement.getQualifiedExpressionForSelector()
            if (qualifiedExpression is KtSafeQualifiedExpression) {
                result.putValue(
                    callElement,
                    KotlinBundle.message(
                        "text.receiver.can.t.be.safely.transformed.to.value.argument",
                        CommonRefactoringUtil.htmlEmphasize(qualifiedExpression.text)
                    )
                )
            }
        }
    }

    private fun registerConflictIfUsed(
        element: PsiNamedElement
    ) {
        if (ReferencesSearch.search(element).filtering { ref ->
                val refElement = ref.element
                !(refElement is KtSimpleNameExpression && refElement.parent is KtValueArgumentName)
            }.filtering { ref ->
                KotlinChangeSignatureConflictFilter.EP_NAME.extensionList.none { it.skipUsage(element, ref) }
            }.findFirst() != null) {
            result.putValue(element, KotlinBundle.message("parameter.used.in.declaration.body.warning", element.name.toString()))
        }
    }
}
