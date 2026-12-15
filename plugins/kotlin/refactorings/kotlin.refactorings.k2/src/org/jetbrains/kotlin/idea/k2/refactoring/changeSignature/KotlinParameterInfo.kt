// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.changeSignature

import com.intellij.openapi.util.NlsSafe
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiReference
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.expressions.expectedType
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisFromWriteAction
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisFromWriteAction
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.resolution.KaExplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaImplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulSymbol
import org.jetbrains.kotlin.analysis.api.resolution.simple
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaReceiverParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.containingDeclaration
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.analysis.api.types.expandedSymbol
import org.jetbrains.kotlin.idea.base.psi.copied
import org.jetbrains.kotlin.idea.base.psi.setCallableTypeReference
import org.jetbrains.kotlin.idea.base.psi.setDefaultValue
import org.jetbrains.kotlin.idea.refactoring.changeSignature.KotlinModifiableParameterInfo
import org.jetbrains.kotlin.idea.refactoring.changeSignature.KotlinValVar
import org.jetbrains.kotlin.idea.refactoring.changeSignature.setValOrVar
import org.jetbrains.kotlin.idea.refactoring.changeSignature.toValVar
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.idea.util.resolveSuccessfulExpressionCall
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtModifierList
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPrimaryConstructor
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtTreeVisitorVoid
import org.jetbrains.kotlin.psi.analysisContext
import org.jetbrains.kotlin.psi.psiUtil.isExpectDeclaration
import org.jetbrains.kotlin.psi.psiUtil.quoteIfNeeded
import org.jetbrains.kotlin.types.Variance

class KotlinParameterInfo(
    /**
     * Indexes in the `context parameters` list and in the `normal` list are different
     */
    override val originalIndex: Int = -1,
    val originalType: KotlinTypeInfo,
    private var name: String,
    override var valOrVar: KotlinValVar,
    override var defaultValueForCall: KtExpression?,
    override var defaultValueAsDefaultParameter: Boolean,
    override var defaultValue: KtExpression?,
    override var isContextParameter: Boolean = false,
    val modifierList: KtModifierList? = null,
    val context: KtElement
) : KotlinModifiableParameterInfo {
    val oldName: String = name
    var currentType: KotlinTypeInfo = originalType
    val wasContextParameter: Boolean = originalIndex > -1 && isContextParameter

    override fun getName(): @NlsSafe String {
        return name
    }

    override fun setType(newType: String) {
        currentType = KotlinTypeInfo(newType, context)
    }

    override fun getOldIndex(): Int {
        return originalIndex
    }

    override val isNewParameter: Boolean
        get() = originalIndex == -1

    override fun getDefaultValue(): @NlsSafe String? {
        return null
    }

    override fun setName(name: @NlsSafe String) {
        this.name = name
    }

    override fun getTypeText(): @NlsSafe String {
        return currentType.text!!
    }

    override fun isUseAnySingleVariable(): Boolean {
        return false
    }

    override fun setUseAnySingleVariable(b: Boolean) {
        throw UnsupportedOperationException()
    }

    /**
     * Reference to parameter index
     *
     * 0, if refers to function's extension receiver in `this` expression
     * Int.MAX_VALUE, if refers to extension's/dispatch's receiver callable
     * [DISPATCH_RECEIVER_INDEX], if refers to the dispatch receiver of a member extension in a labeled `this` expression
     */
    val defaultValueParameterReferences: MutableMap<PsiReference, Int> = mutableMapOf()

    @OptIn(KaAllowAnalysisOnEdt::class)
    fun collectDefaultValueParameterReferences(callable: KtNamedDeclaration) {
        val expression = defaultValueForCall
        val file = expression?.containingFile as? KtFile ?: return
        if (!file.isPhysical && file.analysisContext == null) return
        allowAnalysisOnEdt {
            expression.accept(CollectParameterRefsVisitor(callable))
        }
    }


    fun getInheritedName(inheritor: KtCallableDeclaration?): String {
        val name = this.name.quoteIfNeeded()

        if (wasContextParameter) {
            val contextParameters = inheritor?.contextParameters ?: return name
            if (oldIndex < 0 || oldIndex >= contextParameters.size) return name
            return contextParameters[oldIndex].name ?: name
        }

        if (inheritor is KtFunctionLiteral && inheritor.valueParameters.isEmpty() && oldIndex == 0) {
            //preserve default name
            return "it"
        }
        if (inheritor == null || oldIndex < 0 || oldIndex >= inheritor.valueParameters.size) return name

        val indexInVariableParameters = oldIndex - (if (inheritor.receiverTypeReference != null) 1 else 0)
        if (indexInVariableParameters < 0) return name
        val inheritedName = inheritor.valueParameters[indexInVariableParameters].name
        if (inheritedName == null || inheritedName == oldName) {
            return name
        }
        return inheritedName
    }

    @OptIn(KaAllowAnalysisOnEdt::class, KaAllowAnalysisFromWriteAction::class)
    fun requiresExplicitType(inheritedCallable: KtElement?): Boolean {
        if (inheritedCallable is KtFunctionLiteral) {
            allowAnalysisFromWriteAction {
                allowAnalysisOnEdt {
                    analyze(inheritedCallable) {
                        val expectedType = inheritedCallable.expectedType
                        return expectedType == null || expectedType is KaFunctionType
                    }
                }
            }
        }
        return true
    }

    private fun getOriginalParameter(inheritedCallable: KtDeclaration?): KtParameter? {
        if (isContextParameter || wasContextParameter) return null
        val indexInVariableParameters = oldIndex - (if ((inheritedCallable as? KtCallableDeclaration)?.receiverTypeReference != null) 1 else 0)
        return (inheritedCallable as? KtCallableDeclaration)?.valueParameters?.getOrNull(indexInVariableParameters)
    }

    private fun buildNewParameter(inheritedCallable: KtDeclaration?, baseFunction: PsiElement, isInherited: Boolean): KtParameter {
        val psiFactory = KtPsiFactory(context.project)

        val buffer = StringBuilder()
        if (modifierList != null) {
            buffer.append(modifierList.text).append(' ')
        }

        if (valOrVar != KotlinValVar.None && !(baseFunction is KtNamedDeclaration && baseFunction.isExpectDeclaration())) {
            buffer.append(valOrVar).append(' ')
        }

        buffer.append(getInheritedName((inheritedCallable as? KtCallableDeclaration)?.takeIf { isInherited }))

        if (requiresExplicitType(inheritedCallable)) {
            buffer.append(": ")
            buffer.append(
                try {
                    psiFactory.createType(typeText, inheritedCallable, baseFunction, Variance.IN_VARIANCE).getTypeText()
                } catch (_: Throwable) {
                    typeText
                }
            )
        }

        if (!isInherited && !isContextParameter) {
            defaultValue?.let { buffer.append(" = ").append(it.text) }
        }

        return psiFactory.createParameter(buffer.toString())
    }

    fun getDeclarationSignature(inheritedCallable: KtDeclaration?, baseFunction: PsiElement, isInherited: Boolean): KtParameter {
        val originalParameter = getOriginalParameter(inheritedCallable)
            ?: return buildNewParameter(inheritedCallable, baseFunction, isInherited)

        val psiFactory = KtPsiFactory(originalParameter.project)
        val newParameter = originalParameter.copied()

        if (valOrVar != newParameter.valOrVarKeyword.toValVar() && !(baseFunction is KtNamedDeclaration && baseFunction.isExpectDeclaration())) {
            newParameter.setValOrVar(valOrVar)
        }

        val newName = getInheritedName((inheritedCallable as? KtCallableDeclaration)?.takeIf { isInherited })
        if (newParameter.name != newName) {
            newParameter.setName(newName.quoteIfNeeded())
        }

        if ((newParameter.typeReference != null || requiresExplicitType(inheritedCallable)) &&
            (currentType.text != originalType.text || newParameter.typeReference == null) ) {
            newParameter.setCallableTypeReference(psiFactory.createType(typeText, inheritedCallable, baseFunction, Variance.IN_VARIANCE))
        }

        if (!isInherited && isNewParameter) {
            // don't override unchanged default values
            defaultValue?.let { newParameter.setDefaultValue(it) }
        }

        return newParameter
    }

    private inner class CollectParameterRefsVisitor(
        private val callableDeclaration: KtNamedDeclaration,
    ) : KtTreeVisitorVoid() {
        override fun visitSimpleNameExpression(expression: KtSimpleNameExpression) {
            val ref = expression.mainReference
            val parameterIndex = targetToCollect(expression) ?: return
            defaultValueParameterReferences[ref] = parameterIndex
        }

        private fun targetToCollect(expression: KtSimpleNameExpression): Int? {

            analyze(expression) {
                val target = expression.resolveSuccessfulSymbol()
                val declarationSymbol = callableDeclaration.symbol as? KaCallableSymbol ?: return null
                val thisExpression = expression.parent as? KtThisExpression
                val className = (declarationSymbol.containingDeclaration as? KaClassSymbol)?.name?.asString()
                if (thisExpression?.instanceReference == expression && declarationSymbol.receiverParameter != null && className != null &&
                    thisExpression.getLabelName() == className
                ) {
                    return DISPATCH_RECEIVER_INDEX
                }
                if (target is KaValueParameterSymbol) {
                    if (declarationSymbol is KaFunctionSymbol && target.containingDeclaration == declarationSymbol) {
                        return declarationSymbol.valueParameters.indexOf(target) + (if ((callableDeclaration as? KtCallableDeclaration)?.receiverTypeReference != null) 1 else 0)
                    }

                    if (declarationSymbol.receiverParameter != null &&
                        (target.containingDeclaration as? KaConstructorSymbol)?.containingDeclaration == declarationSymbol.receiverParameter?.returnType?.expandedSymbol
                    ) {
                        return Int.MAX_VALUE
                    }
                    return null
                }

                if (target is KaPropertySymbol && declarationSymbol is KaConstructorSymbol &&
                    isOwnPropertyAccess(expression, declarationSymbol.containingDeclaration)
                ) {
                    val parameterIndex = declarationSymbol.valueParameters.indexOfFirst { it.primaryConstructorProperty == target }
                    if (parameterIndex >= 0) {
                        return parameterIndex
                    }
                }

                if (target is KaReceiverParameterSymbol && declarationSymbol.receiverParameter == target) {
                    //this which refers to function's receiver
                    return 0
                }

                val symbol = expression.resolveSuccessfulExpressionCall()?.simple
                (symbol?.dispatchReceiver as? KaImplicitReceiverValue)?.symbol
                    ?.takeIf { it == declarationSymbol.receiverParameter || it == declarationSymbol.containingDeclaration }
                    ?.let { return Int.MAX_VALUE }
                (symbol?.extensionReceiver as? KaImplicitReceiverValue)?.symbol
                    ?.takeIf { it == declarationSymbol.receiverParameter || it == declarationSymbol.containingDeclaration }
                    ?.let { return Int.MAX_VALUE }

                val parent = expression.parent
                if (parent is KtThisExpression && parent.getLabelName() == null && declarationSymbol.receiverParameter == null) {
                    return Int.MAX_VALUE
                }
            }

            return null
        }

        /**
         * Whether the property access [expression] has the `this` of [classSymbol] as its dispatch receiver, implicit or explicit, labeled or
         * not. For example, `a`, `this.a` and `this@A.a` in `class A(val a: Int)` do, `other.a` and `a` in `with(other) { a }` do not.
         */
        context(_: KaSession)
        private fun isOwnPropertyAccess(expression: KtSimpleNameExpression, classSymbol: KaSymbol?): Boolean {
            return when (val dispatchReceiver = expression.resolveSuccessfulExpressionCall()?.simple?.dispatchReceiver) {
                is KaImplicitReceiverValue -> dispatchReceiver.symbol == classSymbol
                is KaExplicitReceiverValue -> {
                    (KtPsiUtil.safeDeparenthesize(dispatchReceiver.expression) as? KtThisExpression)?.resolveSuccessfulSymbol() == classSymbol
                }
                else -> false
            }
        }
    }
}

/**
 * Marks a reference to the dispatch receiver of a member extension in [KotlinParameterInfo.defaultValueParameterReferences].
 * For example, in `class A(val a: Int) { fun B.foo() = this@A.a }` the value `this@A.a` uses the instance of `A`. Each call
 * replaces `this@A` with its own instance of `A`, the way a parameter is replaced with its argument.
 */
internal const val DISPATCH_RECEIVER_INDEX: Int = Int.MIN_VALUE

fun defaultValOrVar(callableDescriptor: KtDeclaration): KotlinValVar {
    if (callableDescriptor is KtConstructor<*>) {
        val classOrObject = callableDescriptor.getContainingClassOrObject()
        if (classOrObject.isAnnotation() || classOrObject.isData() && callableDescriptor is KtPrimaryConstructor) {
            return KotlinValVar.Val
        }
    }

    if (callableDescriptor is KtClass) {
        if (callableDescriptor.isAnnotation() || callableDescriptor.isData()) {
            return KotlinValVar.Val
        }
    }

    return KotlinValVar.None
}
