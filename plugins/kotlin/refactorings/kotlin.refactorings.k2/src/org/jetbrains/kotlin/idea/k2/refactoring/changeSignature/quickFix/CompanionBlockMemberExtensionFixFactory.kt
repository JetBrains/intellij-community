// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.quickFix

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.fir.diagnostics.KaFirDiagnostic
import org.jetbrains.kotlin.analysis.api.scopes.memberScope
import org.jetbrains.kotlin.analysis.api.scopes.staticDeclaredMemberScope
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.containingDeclaration
import org.jetbrains.kotlin.analysis.api.symbols.receiverType
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaDefinitelyNotNullType
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.analysis.api.types.defaultType
import org.jetbrains.kotlin.analysis.api.types.expandedSymbol
import org.jetbrains.kotlin.config.LanguageFeature
import org.jetbrains.kotlin.idea.base.analysis.api.utils.KtSymbolFromIndexProvider
import org.jetbrains.kotlin.idea.base.projectStructure.languageVersionSettings
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.api.applicators.fixes.KotlinQuickFixFactory
import org.jetbrains.kotlin.idea.codeinsight.api.classic.quickfixes.KotlinQuickFixAction
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.KotlinChangeInfo
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.KotlinChangeSignatureProcessor
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.KotlinMethodDescriptor
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.quickFix.ReceiverParameterChangeSignatureUtils.collectUsedTypeParameters
import org.jetbrains.kotlin.idea.k2.refactoring.changeSignature.quickFix.ReceiverParameterChangeSignatureUtils.isReceiverUsedInside
import org.jetbrains.kotlin.idea.refactoring.conflicts.areSameSignatures
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import org.jetbrains.kotlin.psi.psiUtil.isFromCompanionBlock

object CompanionBlockMemberExtensionFixFactory {
    val companionBlockMemberExtension: KotlinQuickFixFactory.IntentionBased<KaFirDiagnostic.CompanionBlockMemberExtension> =
        KotlinQuickFixFactory.IntentionBased { diagnostic: KaFirDiagnostic.CompanionBlockMemberExtension ->
            val declaration = diagnostic.psi.getParentOfType<KtCallableDeclaration>(strict = false)
                ?.takeIf { it is KtNamedFunction || it is KtProperty }
                ?: return@IntentionBased emptyList()
            val receiverTypeReference = declaration.receiverTypeReference ?: return@IntentionBased emptyList()

            val [isReceiverUsed, canRemoveReceiver] = analyze(declaration) {
                val usedTypeParametersInReceiver = collectUsedTypeParameters(receiverTypeReference)
                val usedReifiedTypeParametersInReceiver = usedTypeParametersInReceiver.filterTo(mutableSetOf()) { it.isReified }
                isReceiverUsedInside(declaration, usedReifiedTypeParametersInReceiver) to
                        (!declaration.isOnlySourceOfReturnTypeParameter(usedTypeParametersInReceiver) &&
                                !declaration.hasCompanionBlockClashWithoutReceiver())
            }

            buildList<KotlinQuickFixAction<*>> {
                if (isReceiverUsed) {
                    if (declaration is KtNamedFunction) {
                        add(ConvertReceiverToParameterFix(declaration))
                        if (receiverTypeReference.languageVersionSettings.supportsFeature(LanguageFeature.ContextParameters)) {
                            add(ConvertReceiverToContextParameterFix(declaration))
                        }
                    }
                } else if (canRemoveReceiver) {
                    add(RemoveReceiverParameterFix(declaration))
                }
            }
        }

    /**
     * Returns whether the receiver is the only source of a type parameter of the return type, as in `fun <T> T.gen(): List<T>`.
     * A call without the receiver cannot infer such a type parameter.
     */
    context(_: KaSession)
    private fun KtCallableDeclaration.isOnlySourceOfReturnTypeParameter(typeParametersInReceiver: Set<KaTypeParameterSymbol>): Boolean {
        if (typeParametersInReceiver.isEmpty()) return false
        val declarationSymbol = symbol as? KaCallableSymbol ?: return false
        val inferredFromParameters = declarationSymbol.valueParameterTypes().flatMap { it.typeParameters() }.toSet()
        return declarationSymbol.returnType.typeParameters().any { it in typeParametersInReceiver && it !in inferredFromParameters }
    }

    private fun KaType.typeParameters(): Sequence<KaTypeParameterSymbol> = when (this) {
        is KaTypeParameterType -> sequenceOf(symbol)
        is KaClassType -> typeArguments.asSequence().flatMap { it.type?.typeParameters().orEmpty() }
        is KaFlexibleType -> lowerBound.typeParameters() + upperBound.typeParameters()
        is KaDefinitelyNotNullType -> original.typeParameters()
        else -> emptySequence()
    }

    /**
     * Returns whether the declaration without its receiver clashes with another callable of the containing class.
     * A clash is a companion block member or an instance member, declared or inherited, with the same signature.
     * The JVM signatures of a companion block member and an instance member are the same, and a call binds to the instance member.
     * A companion extension of the class with the same signature also clashes: its calls bind to the new companion block member.
     */
    context(_: KaSession)
    private fun KtCallableDeclaration.hasCompanionBlockClashWithoutReceiver(): Boolean {
        val declarationSymbol = symbol as? KaCallableSymbol ?: return false
        val name = declarationSymbol.callableId?.callableName ?: return false
        val classSymbol = declarationSymbol.containingDeclaration as? KaClassSymbol ?: return false

        fun isClash(candidate: KaCallableSymbol, candidateReceiverType: KaType?): Boolean =
            candidate != declarationSymbol &&
                    (candidate is KaFunctionSymbol) == (declarationSymbol is KaFunctionSymbol) &&
                    areSameSignatures(
                        receiverType1 = null,
                        receiverType2 = candidateReceiverType,
                        parameterTypes1 = declarationSymbol.valueParameterTypes(),
                        parameterTypes2 = candidate.valueParameterTypes(),
                        c1 = declarationSymbol.contextParameters,
                        c2 = candidate.contextParameters,
                    )

        val companionBlockMembers = classSymbol.staticDeclaredMemberScope.callables(name)
            .filter { (it.psi as? KtCallableDeclaration)?.isFromCompanionBlock == true }
        if (companionBlockMembers.any { isClash(it, it.receiverType) }) return true

        if (classSymbol.memberScope.callables(name).any { isClash(it, it.receiverType) }) return true

        if (!languageVersionSettings.supportsFeature(LanguageFeature.CompanionExtensions)) return false
        return KtSymbolFromIndexProvider(containingKtFile).getExtensionCallableSymbolsByName(
            name = name,
            receiverTypes = listOf(classSymbol.defaultType),
            psiFilter = { it.hasModifier(KtTokens.COMPANION_KEYWORD) },
        ).any { it.receiverType?.expandedSymbol == classSymbol && isClash(it, candidateReceiverType = null) }
    }

    private fun KaCallableSymbol.valueParameterTypes(): List<KaType> =
        (this as? KaFunctionSymbol)?.valueParameters?.map { it.returnType }.orEmpty()

    private class ConvertReceiverToParameterFix(
        function: KtNamedFunction,
    ) : KotlinQuickFixAction<KtNamedFunction>(function) {
        override fun invoke(project: Project, editor: Editor?, file: KtFile) {
            val function = element ?: return
            val changeInfo = function.toCreateChangeInfo()
            changeInfo.receiverParameterInfo = null
            KotlinChangeSignatureProcessor(project, changeInfo).run()
        }

        override fun startInWriteAction(): Boolean = false
        override fun getText(): String = familyName
        override fun getFamilyName(): String = KotlinBundle.message("convert.receiver.to.parameter")
    }

    private class ConvertReceiverToContextParameterFix(
        function: KtNamedFunction,
    ) : KotlinQuickFixAction<KtNamedFunction>(function) {
        override fun invoke(project: Project, editor: Editor?, file: KtFile) {
            val function = element ?: return
            val changeInfo = function.toCreateChangeInfo()
            val oldReceiverInfo = changeInfo.oldReceiverInfo ?: return
            oldReceiverInfo.isContextParameter = true
            changeInfo.receiverParameterInfo = null
            KotlinChangeSignatureProcessor(project, changeInfo).also {
                it.prepareSuccessfulSwingThreadCallback = Runnable { }
            }.run()
        }

        override fun startInWriteAction(): Boolean = false
        override fun getText(): String = familyName
        override fun getFamilyName(): String = KotlinBundle.message("convert.receiver.parameter.to.context.parameter")
    }

    private fun KtNamedFunction.toCreateChangeInfo(): KotlinChangeInfo =
        KotlinChangeInfo(KotlinMethodDescriptor(this))
}
