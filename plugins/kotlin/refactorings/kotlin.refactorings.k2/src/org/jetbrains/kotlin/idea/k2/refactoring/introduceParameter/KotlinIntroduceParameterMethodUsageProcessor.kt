// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.refactoring.introduceParameter

import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiArrayInitializerExpression
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiExpression
import com.intellij.psi.PsiField
import com.intellij.psi.PsiLocalVariable
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNewExpression
import com.intellij.psi.PsiParameter
import com.intellij.psi.PsiReferenceExpression
import com.intellij.psi.PsiSuperExpression
import com.intellij.psi.PsiThisExpression
import com.intellij.psi.SyntaxTraverser
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.refactoring.RefactoringBundle
import com.intellij.refactoring.changeSignature.JavaChangeInfoImpl
import com.intellij.refactoring.changeSignature.ParameterInfoImpl
import com.intellij.refactoring.introduceParameter.IntroduceParameterData
import com.intellij.refactoring.introduceParameter.IntroduceParameterMethodUsagesProcessor
import com.intellij.refactoring.util.CanonicalTypes
import com.intellij.refactoring.util.RefactoringUIUtil
import com.intellij.usageView.UsageInfo
import com.intellij.util.containers.MultiMap
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.javaInterop.asKaType
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisFromWriteAction
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisFromWriteAction
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderer
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaClassLikeSymbol
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.lowerBoundIfFlexible
import org.jetbrains.kotlin.analysis.api.visibility.isPublicApi
import org.jetbrains.kotlin.asJava.unwrapped
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.KotlinChangeInfo
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.KotlinChangeInfoBase
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.KotlinChangeSignatureUsageProcessor
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.KotlinMethodDescriptor
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.KotlinParameterInfo
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.KotlinTypeInfo
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.fromJavaChangeInfo
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.usages.KotlinConstructorDelegationCallUsage
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.usages.KotlinFunctionCallUsage
import org.jetbrains.kotlin.idea.refactoring.changeSignature.KotlinValVar
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.idea.searching.inheritors.findAllOverridings
import org.jetbrains.kotlin.idea.util.renderToStringIfPresent
import org.jetbrains.kotlin.idea.util.withQualifiedDenotableSubtypes
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtConstructorDelegationCall
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtReferenceExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.psiUtil.getNonStrictParentOfType
import org.jetbrains.kotlin.psi.psiUtil.getParentOfTypeAndBranch

class KotlinIntroduceParameterMethodUsageProcessor : IntroduceParameterMethodUsagesProcessor {
    override fun isMethodUsage(usage: UsageInfo): Boolean = (usage.element as? KtElement)?.let {
        it.getParentOfTypeAndBranch<KtCallElement>(true) { calleeExpression } != null
    } ?: false

    /**
     * Finds what the legacy change of the signature leaves broken in Kotlin, with a conflict on each such element:
     * - a Kotlin call when [convertInitializer] cannot make a Kotlin value of the Java initializer: `J().foo(1)` would get `x + 1` of the
     *   field `x`;
     * ```java
     * class J {
     *     int x;
     *     int foo(int a) {
     *         return a * (<selection>x + 1</selection>);
     *     }
     * }
     * ```
     * - a Kotlin function of the usages, or a Kotlin overrider of it, whose body uses a parameter that the refactoring removes. For example,
     *   `override fun foo(a: Int, b: Int, c: Int) = a + b + c` of the Java method `foo` whose parameters `a` and `b` become the new parameter
     *   `new A(a + b)`.
     * - a Kotlin function that gets a parameter of a type less visible than itself. For example, the public `fun foo(a: Int)` of a Kotlin base
     *   class cannot get the parameter `a1: A` of a package-private Java class `A`.
     */
    @OptIn(KaAllowAnalysisOnEdt::class) // the legacy processor asks in preprocessUsages, on the EDT
    override fun findConflicts(data: IntroduceParameterData, usages: Array<UsageInfo>, conflicts: MultiMap<PsiElement, String>) {
        allowAnalysisOnEdt {
            val message = RefactoringBundle.message("is.not.supported.in.the.current.context", RefactoringBundle.message("introduce.parameter.title"))
            if (convertInitializer(data) == null) {
                usages.filter { isMethodUsage(it) }.mapNotNull { it.element }.forEach {
                    conflicts.putValue(it, message)
                }
            }
            findFunctionsUsingRemovedParameter(data, usages).forEach { conflicts.putValue(it, message) }
            collectExposedTypeConflicts(data, usages, conflicts)
        }
    }

    /**
     * The Kotlin value of a Java initializer: its [text] and, by the offset in it, the index of each parameter of the Java method that it uses.
     */
    private class KotlinInitializer(val text: String, val offsetToParameterIndex: Map<Int, Int>)

    /**
     * The Kotlin value of the Java initializer of [data]: its text without the `new` of constructor calls, with the parameters of the method,
     * which each Kotlin call replaces by its arguments. Null if that text is not a Kotlin expression, creates an array, an anonymous class or
     * an object of a qualified `outer.new Inner()`, or uses a local variable of the method, `this`, `super` or an unqualified Java field or
     * method, static imports included.
     */
    private fun convertInitializer(data: IntroduceParameterData): KotlinInitializer? {
        val initializer = data.parameterInitializer?.expression as? PsiExpression ?: return null
        val parameterList = data.methodToReplaceIn.parameterList
        val removedRanges = mutableListOf<TextRange>()
        val javaOffsetToParameterIndex = mutableMapOf<Int, Int>()
        for (element in SyntaxTraverser.psiTraverser(initializer)) {
            when (element) {
                is PsiThisExpression, is PsiSuperExpression, is PsiArrayInitializerExpression -> return null
                is PsiNewExpression -> {
                    val classReference = element.classReference
                    if (classReference == null || element.qualifier != null || element.anonymousClass != null ||
                        element.arrayDimensions.isNotEmpty() || element.arrayInitializer != null
                    ) {
                        return null
                    }
                    removedRanges += TextRange(element.textRange.startOffset, classReference.textRange.startOffset)
                }
                is PsiReferenceExpression if element.qualifierExpression == null -> when (val target = element.resolve()) {
                    is PsiParameter -> {
                        if (target.parent != parameterList) return null
                        val index = parameterList.getParameterIndex(target)
                        javaOffsetToParameterIndex[element.textRange.startOffset] = index
                    }
                    is PsiLocalVariable, is PsiField, is PsiMethod -> return null
                }
            }
        }
        val start = initializer.textRange.startOffset
        val text = StringBuilder(initializer.text)
        for (range in removedRanges.sortedByDescending { it.startOffset }) {
            text.delete(range.startOffset - start, range.endOffset - start)
        }
        if (KtPsiFactory(data.project).createExpressionIfPossible(text.toString()) == null) return null
        val offsetToParameterIndex = javaOffsetToParameterIndex.mapKeys { [offset, _] ->
            offset - start - removedRanges.filter { it.endOffset <= offset }.sumOf { it.length }
        }
        return KotlinInitializer(text.toString(), offsetToParameterIndex)
    }

    private fun findFunctionsUsingRemovedParameter(data: IntroduceParameterData, usages: Array<out UsageInfo>): List<KtFunction> {
        val removedIndices = data.parameterListToRemove
        if (removedIndices.isEmpty()) return emptyList()
        return usages.mapNotNull { it.element as? KtFunction }.filter { function ->
            removedIndices.any { index ->
                val parameter = function.valueParameters.getOrNull(index)
                parameter != null && ReferencesSearch.search(parameter, LocalSearchScope(function)).findFirst() != null
            }
        }
    }

    private fun collectExposedTypeConflicts(data: IntroduceParameterData, usages: Array<out UsageInfo>, conflicts: MultiMap<PsiElement, String>) {
        val changedFunctions = (usages.map { it.element } + data.methodToSearchFor).mapNotNull { it?.unwrapped as? KtFunction }.distinct()
        for (function in changedFunctions) {
            analyze(function) {
                if (!function.symbol.isPublicApi) return@analyze
                val exposedClass = data.forcedType.asKaType(function)?.let { findNonPublicClass(it)?.psi } ?: return@analyze
                val message = KotlinBundle.message(
                    "text.0.will.expose.less.visible.1",
                    RefactoringUIUtil.getDescription(function, true),
                    RefactoringUIUtil.getDescription(exposedClass, true),
                )
                conflicts.putValue(function, StringUtil.capitalize(message))
            }
        }
    }

    context(_: KaSession)
    private fun findNonPublicClass(type: KaType): KaClassLikeSymbol? {
        val classType = type.lowerBoundIfFlexible() as? KaClassType ?: return null
        return classType.symbol.takeUnless { it.isPublicApi }
            ?: classType.typeArguments.firstNotNullOfOrNull { argument -> argument.type?.let { findNonPublicClass(it) } }
    }

    @OptIn(KaAllowAnalysisFromWriteAction::class, KaAllowAnalysisOnEdt::class) // called under potemkin progress
    override fun processChangeMethodSignature(data: IntroduceParameterData, usage: UsageInfo, usages: Array<out UsageInfo>): Boolean {
        val element = usage.element as? KtFunction ?: return true

        fun createChangeInfo(
            function: KtFunction, data: IntroduceParameterData
        ): KotlinChangeInfoBase {
            val methodDescriptor = KotlinMethodDescriptor(function)
            val changeInfo = KotlinChangeInfo(methodDescriptor)

            data.parameterListToRemove.sortedDescending().forEach { changeInfo.removeParameter(it) }

            val typeText = analyze(function) {
                KaRenderer.withQualifiedDenotableSubtypes.renderToStringIfPresent(data.forcedType.asKaType(function))
            }

            //todo j2k
            val defaultValueForCall = (data.parameterInitializer.expression as? PsiExpression)?.text
            val originalType = KotlinTypeInfo(typeText, function)
            changeInfo.addParameter(
                KotlinParameterInfo(
                    originalIndex = -1,
                    originalType = originalType,
                    name = data.parameterName,
                    valOrVar = KotlinValVar.None,
                    defaultValueForCall = defaultValueForCall?.let {
                        KtPsiFactory.contextual(function).createExpressionIfPossible(defaultValueForCall)
                    },
                    defaultValueAsDefaultParameter = false,
                    defaultValue = null,
                    modifierList = null,
                    context = function
                )
            )
            return changeInfo
        }

        allowAnalysisFromWriteAction {
            allowAnalysisOnEdt {
                val changeInfo = createChangeInfo(element, data) // Java method is already updated at this point
                val kotlinFunctions = element.findAllOverridings().filterIsInstance<KtFunction>().toList()
                val changeSignatureUsageProcessor = KotlinChangeSignatureUsageProcessor()
                (kotlinFunctions + element).forEach {
                    changeSignatureUsageProcessor.updatePrimaryMethod(it, changeInfo, true)
                }
            }
        }

        return true
    }


    override fun processChangeMethodUsage(data: IntroduceParameterData, usage: UsageInfo, usages: Array<out UsageInfo>): Boolean {
        val refElement = usage.element as? KtReferenceExpression ?: return true

        val psiMethod = data.methodToReplaceIn
        val changeInfo = createChangeInfoFromJava(psiMethod, data, usage) ?: return true
        val callElement = refElement.getParentOfTypeAndBranch<KtCallElement>(true) { calleeExpression } ?: return true
        convertInitializer(data)?.let { initializer ->
            val parameter = changeInfo.newParameters.last()
            val value = KtPsiFactory(data.project).createExpression(initializer.text)
            parameter.defaultValueForCall = value
            for ([offset, index] in initializer.offsetToParameterIndex) {
                val reference = value.findElementAt(offset)?.getNonStrictParentOfType<KtSimpleNameExpression>() ?: continue
                parameter.defaultValueParameterReferences[reference.mainReference] = index
            }
        }
        val delegateUsage = if (callElement is KtConstructorDelegationCall) {
            KotlinConstructorDelegationCallUsage(callElement, psiMethod)
        } else {
            KotlinFunctionCallUsage(callElement, psiMethod).also { it.addLostTypeArguments(changeInfo) }
        }
        return delegateUsage.processUsage(changeInfo, callElement, usages) != null
    }

    private fun createChangeInfoFromJava(
        psiMethod: PsiMethod, data: IntroduceParameterData, usage: UsageInfo
    ): KotlinChangeInfoBase? {
        val params = mutableListOf<ParameterInfoImpl>()

        ParameterInfoImpl
            .fromMethod(psiMethod)
            .filterNot { data.parameterListToRemove.contains(it.oldParameterIndex) }
            .forEach(params::add)

        //todo run j2k
        params.add(
            ParameterInfoImpl.create(-1).withName(data.parameterName).withType(data.forcedType)
                .withDefaultValue(data.parameterInitializer.text)
        )

        val returnType = psiMethod.returnType
        val javaChangeInfo = JavaChangeInfoImpl.generateChangeInfo(
            /* method = */ psiMethod,
            /* generateDelegate = */ false,
            /* fixFieldConflicts = */ true,
            /* newVisibility = */ null,
            /* newName = */ psiMethod.name,
            /* newType = */ if (returnType != null) CanonicalTypes.createTypeWrapper(returnType) else null,
            /* parameterInfo = */ params.toTypedArray(),
            /* thrownExceptions = */ emptyArray(),
            /* propagateParametersMethods = */ emptySet(),
            /* propagateExceptionsMethods = */ emptySet()
        )
        return fromJavaChangeInfo(javaChangeInfo, usage, true)
    }

    override fun processAddSuperCall(data: IntroduceParameterData, usage: UsageInfo, usages: Array<out UsageInfo>): Boolean = true

    override fun processAddDefaultConstructor(data: IntroduceParameterData, usage: UsageInfo, usages: Array<out UsageInfo>): Boolean = true
}
