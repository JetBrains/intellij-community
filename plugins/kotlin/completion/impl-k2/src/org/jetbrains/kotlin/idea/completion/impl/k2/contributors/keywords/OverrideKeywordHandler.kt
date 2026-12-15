// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.completion.impl.k2.contributors.keywords

import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.icons.AllIcons
import com.intellij.openapi.project.Project
import com.intellij.psi.createSmartPointer
import com.intellij.ui.RowIcon
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.rendering.KaPiece
import org.jetbrains.kotlin.analysis.api.rendering.KaPieceRenderer
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderer
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderingContext
import org.jetbrains.kotlin.analysis.api.rendering.KaRenderingOutput
import org.jetbrains.kotlin.analysis.api.rendering.KaTextAttribute
import org.jetbrains.kotlin.analysis.api.rendering.append
import org.jetbrains.kotlin.analysis.api.rendering.pushEmpty
import org.jetbrains.kotlin.analysis.api.rendering.renderToString
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.symbols.KaVariableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.containingSymbol
import org.jetbrains.kotlin.analysis.api.symbols.fakeOverrideOriginal
import org.jetbrains.kotlin.analysis.api.symbols.markers.KaNamedSymbol
import org.jetbrains.kotlin.analysis.api.symbols.pointers.restoreSymbol
import org.jetbrains.kotlin.idea.KotlinIconProvider
import org.jetbrains.kotlin.idea.base.analysis.api.utils.shortenReferencesInRange
import org.jetbrains.kotlin.idea.completion.OverridesCompletionLookupElementDecorator
import org.jetbrains.kotlin.idea.completion.impl.k2.ImportStrategyDetector
import org.jetbrains.kotlin.idea.completion.impl.k2.KotlinFirCompletionParameters
import org.jetbrains.kotlin.idea.completion.impl.k2.context.getOriginalDeclarationOrSelf
import org.jetbrains.kotlin.idea.completion.impl.k2.lookups.factories.KotlinFirLookupElementFactory
import org.jetbrains.kotlin.idea.completion.impl.k2.lookups.renderVerbose
import org.jetbrains.kotlin.idea.completion.impl.k2.lookups.withAllowedResolve
import org.jetbrains.kotlin.idea.completion.impl.k2.weighers.PreferAbstractForOverrideWeigher
import org.jetbrains.kotlin.idea.completion.implCommon.keywords.CompletionKeywordHandler
import org.jetbrains.kotlin.idea.core.overrideImplement.BodyType
import org.jetbrains.kotlin.idea.core.overrideImplement.KtClassMember
import org.jetbrains.kotlin.idea.core.overrideImplement.KtOverrideMembersHandler
import org.jetbrains.kotlin.idea.core.overrideImplement.MemberGenerateMode
import org.jetbrains.kotlin.idea.core.overrideImplement.generateMember
import org.jetbrains.kotlin.idea.util.withOnlyModifiers
import org.jetbrains.kotlin.idea.util.withShortNames
import org.jetbrains.kotlin.idea.util.withoutAnnotations
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtPrimaryConstructor
import org.jetbrains.kotlin.psi.KtValVarKeywordOwner
import org.jetbrains.kotlin.psi.psiUtil.getNonStrictParentOfType

internal class OverrideKeywordHandler(
    private val importStrategyDetector: ImportStrategyDetector,
) : CompletionKeywordHandler<KaSession>(KtTokens.OVERRIDE_KEYWORD) {

    context(_: KaSession)
    override fun createLookups(
        parameters: CompletionParameters,
        expression: KtExpression?,
        lookup: LookupElement,
        project: Project,
    ): Collection<LookupElement> {
        val parameters = KotlinFirCompletionParameters.create(parameters)
            ?: return listOf(lookup)

        return createOverrideMemberLookups(
            parameters = parameters,
            declaration = null,
            project = project
        ) + lookup
    }

    context(session: KaSession)
    fun createOverrideMemberLookups(
        parameters: KotlinFirCompletionParameters,
        declaration: KtCallableDeclaration?,
        project: Project,
    ): Collection<LookupElement> {
        val result = mutableListOf<LookupElement>()
        val position = parameters.position
        val isConstructorParameter = position.getNonStrictParentOfType<KtPrimaryConstructor>() != null
        val parent = position.getNonStrictParentOfType<KtClassOrObject>() ?: return result
        val classOrObject = getOriginalDeclarationOrSelf(parent, parameters.originalFile)
        val members = collectMembers(classOrObject, isConstructorParameter)

        for (member in members) {
            val symbolPointer = member.memberInfo.symbolPointer
            val memberSymbol = symbolPointer.restoreSymbol()
            requireNotNull(memberSymbol) { "${symbolPointer::class} can't be restored" }

            if (declaration != null && !canCompleteDeclarationWithMember(declaration, memberSymbol)) continue

            val overrideLookupElement = createLookupElementToGenerateSingleOverrideMember(member, declaration, classOrObject, isConstructorParameter, project)
            PreferAbstractForOverrideWeigher.addWeight(overrideLookupElement)
            result += overrideLookupElement
        }
        return result
    }

    private fun collectMembers(classOrObject: KtClassOrObject, isConstructorParameter: Boolean): List<KtClassMember> {
        val allMembers = KtOverrideMembersHandler().collectMembersToGenerate(classOrObject)
        return if (isConstructorParameter) {
            allMembers.mapNotNull { member ->
                if (member.memberInfo.isProperty) {
                    member.copy(bodyType = BodyType.FromTemplate, preferConstructorParameter = true)
                } else null
            }
        } else allMembers.toList()
    }

    context(_: KaSession)
    private fun canCompleteDeclarationWithMember(
        declaration: KtCallableDeclaration,
        symbolToOverride: KaCallableSymbol
    ): Boolean = when (declaration) {
        is KtFunction -> symbolToOverride is KaNamedFunctionSymbol
        is KtValVarKeywordOwner -> {
            if (symbolToOverride !is KaVariableSymbol) {
                false
            } else {
                // val cannot override var
                !(declaration.isVal && !symbolToOverride.isVal)
            }
        }

        else -> false
    }

    context(session: KaSession)
    private fun createLookupElementToGenerateSingleOverrideMember(
        member: KtClassMember,
        declaration: KtCallableDeclaration?,
        classOrObject: KtClassOrObject,
        isConstructorParameter: Boolean,
        project: Project,
    ): OverridesCompletionLookupElementDecorator {
        val symbolPointer = member.memberInfo.symbolPointer
        val memberSymbol = symbolPointer.restoreSymbol()
        requireNotNull(memberSymbol) { "${symbolPointer::class} can't be restored" }
        check(memberSymbol is KaNamedSymbol)

        val baseIcon = KotlinIconProvider.getBaseIcon(memberSymbol)
        val isImplement = memberSymbol.modality == KaSymbolModality.ABSTRACT
        val additionalIcon = if (isImplement) AllIcons.Gutter.ImplementingMethod else AllIcons.Gutter.OverridingMethod
        val icon = RowIcon(baseIcon, additionalIcon)

        val containingSymbol = memberSymbol.fakeOverrideOriginal.containingSymbol as? KaClassSymbol

        val baseLookupElement = KotlinFirLookupElementFactory.createLookupElement(
            symbol = memberSymbol,
            importStrategyDetector = importStrategyDetector,
        )

        val classOrObjectPointer = classOrObject.createSmartPointer()
        val text = TextRenderer.renderToString(memberSymbol)
        return OverridesCompletionLookupElementDecorator(
            lookupElement = baseLookupElement,
            declaration = declaration,
            text = "override " + text,
            tailText = memberSymbol.contextParameters
                .takeUnless { it.isEmpty() }
                ?.joinToString(prefix = " for ") { it.returnType.renderVerbose() }, // TODO could be a different DeclarationRenderer rendering only tail text information
            isImplement = isImplement,
            icon = icon,
            baseClassName = containingSymbol?.name?.asString(),
            baseClassIcon = member.memberInfo.containingSymbolIcon,
            isConstructorParameter = isConstructorParameter,
            isSuspend = (memberSymbol as? KaNamedFunctionSymbol)?.isSuspend == true,
            generateMember = {
                generateMemberInNewAnalysisSession(classOrObjectPointer.element!!, member, project)
            },
            shortenReferences = { element ->
                shortenReferencesInRange(element.containingKtFile, element.textRange)
            }
        )
    }

    private fun generateMemberInNewAnalysisSession(
        classOrObject: KtClassOrObject,
        member: KtClassMember,
        project: Project
    ) = withAllowedResolve {
        analyze(classOrObject) {
            val symbolPointer = member.memberInfo.symbolPointer
            val symbol = symbolPointer.restoreSymbol()
            requireNotNull(symbol) { "${symbolPointer::class} can't be restored" }
            generateMember(
                project,
                member,
                symbol,
                classOrObject,
                copyDoc = false,
                mode = MemberGenerateMode.OVERRIDE,
            )
        }
    }
}

/**
 * Renders a placeholder body after the function signature, so that the lookup element shows `override fun foo() {...}`.
 *
 * Only a named function gets a placeholder: a property is rendered without one, accessors included.
 */
private object PlaceholderBodyRenderer : KaPieceRenderer<KaFunctionSymbol>(KaPiece.FunctionBody) {
    context(session: KaSession, context: KaRenderingContext, output: KaRenderingOutput)
    override fun render(value: KaFunctionSymbol, next: () -> Unit): Boolean {
        if (value !is KaNamedFunctionSymbol) return false

        output.append(" {...}", KaTextAttribute.Punctuation)
        return true
    }
}

private val TextRenderer: KaRenderer = KaRenderer.withShortNames.copy {
    withoutAnnotations()
    withOnlyModifiers(KtTokens.TYPE_MODIFIER_KEYWORDS)
    push(PlaceholderBodyRenderer)

    /**
     * If lengthy context parameters appear in the beginning of the completion item, the user won't be able to see the entire
     * declaration signature (KTIJ-26587). So they're appended to the end.
     *
     * @see OverrideKeywordHandler.createLookupElementToGenerateSingleOverrideMember
      */
    pushEmpty(KaPiece.ContextParameterList)
}

private val KtValVarKeywordOwner.isVal: Boolean
    get() {
        val elementType = valOrVarKeyword?.node?.elementType
        return elementType == KtTokens.VAL_KEYWORD
    }
