// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeinsight.fixes

import com.intellij.codeInspection.util.IntentionFamilyName
import com.intellij.codeInspection.util.IntentionName
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModCommandAction
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcommand.Presentation
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.util.startOffset
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.ShortenStrategy
import org.jetbrains.kotlin.analysis.api.components.resolveToSymbols
import org.jetbrains.kotlin.analysis.api.expressions.expressionType
import org.jetbrains.kotlin.analysis.api.fir.diagnostics.KaFirDiagnostic
import org.jetbrains.kotlin.analysis.api.resolution.KaImplicitInvokeCall
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulCall
import org.jetbrains.kotlin.analysis.api.resolution.simple
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.scopes.memberScope
import org.jetbrains.kotlin.analysis.api.scopes.staticDeclaredMemberScope
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.receiverType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.allSupertypes
import org.jetbrains.kotlin.analysis.api.types.expandedSymbol
import org.jetbrains.kotlin.analysis.api.types.fullyExpandedType
import org.jetbrains.kotlin.config.LanguageFeature
import org.jetbrains.kotlin.idea.base.analysis.api.utils.KtSymbolFromIndexProvider
import org.jetbrains.kotlin.idea.base.analysis.api.utils.shortenReferences
import org.jetbrains.kotlin.idea.base.projectStructure.languageVersionSettings
import org.jetbrains.kotlin.idea.base.psi.replaced
import org.jetbrains.kotlin.idea.base.psi.safeDeparenthesize
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.intentions.KotlinPsiUpdateModCommandAction
import org.jetbrains.kotlin.idea.codeinsight.api.applicators.fixes.KotlinQuickFixFactory
import org.jetbrains.kotlin.idea.codeinsight.api.classic.quickfixes.KotlinQuickFixAction
import org.jetbrains.kotlin.idea.codeinsight.api.classic.quickfixes.quickFixesPsiBasedFactory
import org.jetbrains.kotlin.idea.codeinsight.intentions.branchedTransformations.isPure
import org.jetbrains.kotlin.idea.k2.refactoring.move.descriptor.K2MoveDescriptor
import org.jetbrains.kotlin.idea.k2.refactoring.move.descriptor.K2MoveOperationDescriptor
import org.jetbrains.kotlin.idea.k2.refactoring.move.descriptor.K2MoveSourceDescriptor
import org.jetbrains.kotlin.idea.k2.refactoring.move.descriptor.K2MoveTargetDescriptor
import org.jetbrains.kotlin.idea.k2.refactoring.move.processor.K2MoveDeclarationsRefactoringProcessor
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.idea.util.CommentSaver
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.render
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.psiUtil.allChildren
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.containingClass
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject
import org.jetbrains.kotlin.psi.psiUtil.getNonStrictParentOfType
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedElement
import org.jetbrains.kotlin.psi.psiUtil.getReceiverExpression
import org.jetbrains.kotlin.psi.psiUtil.isFromCompanionBlock
import org.jetbrains.kotlin.resolution.KtResolvableCall

internal object CompanionMemberFixFactories {

    val unresolvedReferenceFactory: KotlinQuickFixFactory.ModCommandBased<KaFirDiagnostic.UnresolvedReference> =
        KotlinQuickFixFactory.ModCommandBased { diagnostic: KaFirDiagnostic.UnresolvedReference ->
            createFixes(diagnostic.psi)
        }

    val ofOverloadsInBlockAndObjectFactory = quickFixesPsiBasedFactory<PsiElement> { psiElement ->
        val declaration = psiElement.getNonStrictParentOfType<KtNamedDeclaration>() ?: return@quickFixesPsiBasedFactory emptyList()
        listOfNotNull(createMoveOverloadFix(declaration))
    }

    val inapplicableOperatorModifierFactory = quickFixesPsiBasedFactory<PsiElement> { psiElement ->
        val function = psiElement.getNonStrictParentOfType<KtNamedFunction>()
        if (function?.isFromCompanionBlock != true) return@quickFixesPsiBasedFactory emptyList()
        listOf(MoveToCompanionObjectFix(function))
    }

    private fun createMoveOverloadFix(declaration: KtNamedDeclaration): MoveToCompanionFix? =
        when {
            declaration.isFromCompanionBlock -> MoveToCompanionObjectFix(declaration)
            (declaration.containingClassOrObject as? KtObjectDeclaration)?.isCompanion() == true -> MoveToCompanionBlockFix(declaration)
            else -> return null
        }

    context(_: KaSession)
    private fun createFixes(diagnosticPsi: PsiElement): List<ModCommandAction> {
        val reference = findReferenceExpression(diagnosticPsi) ?: return emptyList()

        val qualified = reference.getQualifiedElement() as? KtQualifiedExpression ?: return emptyList()
        // do not suggest when side effects possible
        if (!isReceiverPure(qualified)) return emptyList()

        val receiverType = reference.getReceiverExpression()?.expressionType?.fullyExpandedType ?: return emptyList()

        val name = reference.getReferencedNameAsName()
        val targetsByClass = findCompanionDeclarations(name, receiverType, qualified)
        val targets = targetsByClass.values.flatten().toSet()
        if (targets.isEmpty()) return emptyList()

        val selectorText = qualified.selectorExpression?.text ?: return emptyList()

        if (resolvesTo(qualified, selectorText, targets)) return listOf(RemoveInstanceReceiverForCompanionMemberFix(qualified))

        for ((classSymbol, classTargets) in targetsByClass) {
            val classId = classSymbol.classId ?: continue
            val fqClassName = classId.asSingleFqName().render()
            if (resolvesTo(qualified, "$fqClassName.$selectorText", classTargets)) {
                return listOf(ReplaceInstanceReceiverWithClassNameFix(qualified, fqClassName, classId.shortClassName.asString()))
            }
        }
        return emptyList()
    }

    private fun findReferenceExpression(diagnosticPsi: PsiElement): KtSimpleNameExpression? {
        val reference = when (diagnosticPsi) {
            is KtSimpleNameExpression -> diagnosticPsi
            is KtCallExpression -> diagnosticPsi.calleeExpression as? KtSimpleNameExpression
            is KtQualifiedExpression -> findReferenceExpression(diagnosticPsi.selectorExpression ?: return null)

            else -> null
        } ?: return null

        if (reference.parent is KtCallableReferenceExpression) return null
        return reference
    }

    /**
     * Returns the companion declarations with the [name] for each class that can qualify them, the class of the receiver first.
     * The classes are the class of the receiver, the classes of the bounds of a type parameter, and their supertypes.
     * A companion can be a companion object, a companion block or a companion extension.
     * The latter two are only possible when the corresponding language feature is enabled.
     */
    context(_: KaSession)
    private fun findCompanionDeclarations(
        name: Name,
        receiverType: KaType,
        qualified: KtQualifiedExpression,
    ): Map<KaNamedClassSymbol, Set<KtCallableDeclaration>> {
        val languageVersionSettings = qualified.languageVersionSettings
        val supportsCompanionBlocks = languageVersionSettings.supportsFeature(LanguageFeature.CompanionBlocks)

        val classSymbols = (sequenceOf(receiverType) + receiverType.allSupertypes)
            .mapNotNull { it.expandedSymbol as? KaNamedClassSymbol }
            .distinct()

        val result = LinkedHashMap<KaNamedClassSymbol, MutableSet<KtCallableDeclaration>>()
        fun add(classSymbol: KaNamedClassSymbol, callables: Sequence<KaCallableSymbol>) {
            callables
                .filter { it.isVisible(qualified) }
                .mapNotNull { it.psi as? KtCallableDeclaration }
                .forEach { result.getOrPut(classSymbol) { mutableSetOf() }.add(it) }
        }

        for (classSymbol in classSymbols) {
            add(classSymbol, classSymbol.companionObject?.memberScope?.callables(name).orEmpty())
            if (supportsCompanionBlocks) {
                add(
                    classSymbol,
                    classSymbol.staticDeclaredMemberScope.callables(name)
                        .filter { (it.psi as? KtCallableDeclaration)?.isFromCompanionBlock == true },
                )
            }
        }

        if (languageVersionSettings.supportsFeature(LanguageFeature.CompanionExtensions)) {
            KtSymbolFromIndexProvider(qualified.containingKtFile).getExtensionCallableSymbolsByName(
                name = name,
                receiverTypes = listOf(receiverType),
                psiFilter = { it.hasModifier(KtTokens.COMPANION_KEYWORD) },
            ).forEach { extension ->
                val classSymbol = extension.receiverType?.expandedSymbol as? KaNamedClassSymbol ?: return@forEach
                add(classSymbol, sequenceOf(extension))
            }
        }

        return result
    }

    private fun isReceiverPure(qualified: KtQualifiedExpression): Boolean = qualified.receiverExpression.isPureReceiver()

    /**
     * Returns whether the receiver has no side effects, so the fix can drop it.
     * In addition to [isPure], `this`, a class, an object and an enum entry are pure, also as a qualifier, as in `this.p` and `Color.RED`.
     */
    private fun KtExpression.isPureReceiver(): Boolean = when (val expression = safeDeparenthesize()) {
        is KtThisExpression -> true
        is KtDotQualifiedExpression -> expression.receiverExpression.isPureReceiver() && expression.selectorExpression?.isPureReceiver() == true
        is KtSimpleNameExpression -> expression.isPure() || expression.mainReference.resolve() is KtClassOrObject
        else -> expression.isPure()
    }

    private fun resolvesTo(
        qualified: KtQualifiedExpression,
        expressionText: String,
        targets: Set<KtCallableDeclaration>,
    ): Boolean {
        val fragment = KtPsiFactory.contextual(qualified).createExpressionCodeFragment(expressionText, context = qualified)
        val content = fragment.getContentElement() as? KtResolvableCall ?: return false
        return analyze(content) {
            val call = content.resolveSuccessfulCall()?.simple ?: return@analyze false
            if (call is KaImplicitInvokeCall) {
                // A call of a property of a functional type, as in `Handlers.handler()`, calls `invoke` of the property value
                val callee = (content as? KtQualifiedExpression)?.selectorExpression ?: content
                val calleeName = (callee as? KtCallExpression)?.calleeExpression as? KtSimpleNameExpression ?: return@analyze false
                calleeName.mainReference.resolveToSymbols().any { it.psi in targets }
            } else {
                call.symbol.psi in targets
            }
        }
    }
}

private sealed class MoveToCompanionFix(
    declaration: KtNamedDeclaration
) : KotlinQuickFixAction<KtNamedDeclaration>(declaration) {
    protected abstract val actionName: @IntentionName String

    protected abstract fun getTarget(declaration: KtNamedDeclaration): K2MoveTargetDescriptor.Declaration<*>?

    override fun getText(): @IntentionName String = actionName

    override fun getFamilyName(): @IntentionFamilyName String = actionName

    override fun isAvailable(project: Project, editor: Editor?, file: KtFile): Boolean {
        val declaration = element ?: return false
        return getTarget(declaration) != null
    }

    override fun invoke(project: Project, editor: Editor?, file: KtFile) {
        val declaration = element ?: return
        val target = getTarget(declaration) ?: return
        val moveDescriptor = K2MoveDescriptor.Declarations(
            project = project,
            source = K2MoveSourceDescriptor.ElementSource(setOf(declaration)),
            target = target,
        )
        val descriptor = K2MoveOperationDescriptor.Declarations(
            project = project,
            moveDescriptors = listOf(moveDescriptor),
            searchForText = false,
            searchInComments = false,
            searchReferences = true,
            dirStructureMatchesPkg = false,
        )
        val processor = object : K2MoveDeclarationsRefactoringProcessor(descriptor) {
            override fun openFilesAfterMoving(movedElements: List<SmartPsiElementPointer<KtNamedDeclaration>>) {
                val movedElement = movedElements.singleOrNull()?.element?.takeIf { it.isValid } ?: return
                val caretModel = editor?.takeIf { !it.isDisposed }?.caretModel ?: return
                caretModel.moveToOffset(movedElement.startOffset)
            }
        }
        processor.setPrepareSuccessfulSwingThreadCallback { }
        processor.run()
    }

    override fun startInWriteAction(): Boolean = false
}

private class MoveToCompanionObjectFix(
    declaration: KtNamedDeclaration
) : MoveToCompanionFix(declaration) {
    override val actionName: String
        get() = KotlinBundle.message("move.to.companion.object")

    override fun getTarget(declaration: KtNamedDeclaration): K2MoveTargetDescriptor.Declaration<*>? {
        val containingClass = declaration.containingClassOrObject as? KtClass ?: return null
        return K2MoveTargetDescriptor.CompanionObject(containingClass)
    }
}

private class MoveToCompanionBlockFix(
    declaration: KtNamedDeclaration
) : MoveToCompanionFix(declaration) {
    override val actionName: String
        get() = KotlinBundle.message("move.to.companion.block")

    override fun getTarget(declaration: KtNamedDeclaration): K2MoveTargetDescriptor.Declaration<*>? {
        val companionObject = declaration.containingClassOrObject as? KtObjectDeclaration ?: return null
        if (!companionObject.isCompanion()) return null
        val containingClass = companionObject.containingClass() ?: return null
        return K2MoveTargetDescriptor.CompanionBlock(containingClass)
    }
}

class ReplaceInstanceReceiverWithClassNameFix(
    element: KtQualifiedExpression,
    private val fqClassName: String,
    private val className: String,
) : KotlinPsiUpdateModCommandAction.ElementBased<KtQualifiedExpression, String>(element, fqClassName) {

    override fun invoke(
        actionContext: ActionContext,
        element: KtQualifiedExpression,
        elementContext: String,
        updater: ModPsiUpdater,
    ) {
        if (element.selectorExpression == null) return
        val receiver = element.receiverExpression
        val operationToken = element.operationTokenNode.psi
        val replacementText = element.allChildren.joinToString("") { child ->
            when (child) {
                receiver -> elementContext + receiver.commentsText()
                operationToken -> "."
                else -> child.text
            }
        }
        val replacement = KtPsiFactory(actionContext.project).createExpression(replacementText)
        shortenReferences(
            element = element.replaced(replacement),
            callableShortenStrategy = { ShortenStrategy.DO_NOT_SHORTEN },
        )
    }

    /** Keeps the comments of the replaced receiver, as in `(e /* c */).foo()`. An end-of-line comment ends with a line break. */
    private fun KtExpression.commentsText(): String = collectDescendantsOfType<PsiComment>().joinToString("") { comment ->
        if (comment.tokenType == KtTokens.EOL_COMMENT) " ${comment.text}\n" else " ${comment.text}"
    }

    override fun getActionPresentation(context: ActionContext, element: KtQualifiedExpression): Presentation =
        Presentation.of(
            KotlinBundle.message("fix.companion.member.replace.receiver.text", className)
        )

    override fun getFamilyName(): @IntentionFamilyName String =
        KotlinBundle.message("fix.companion.member.replace.receiver.family")
}

class RemoveInstanceReceiverForCompanionMemberFix(
    element: KtQualifiedExpression,
) : KotlinPsiUpdateModCommandAction.ElementContextless<KtQualifiedExpression>(element) {

    override fun invoke(context: ActionContext, element: KtQualifiedExpression, updater: ModPsiUpdater) {
        val selectorExpression = element.selectorExpression ?: return
        val commentSaver = CommentSaver(element)
        commentSaver.restore(element.replace(selectorExpression))
    }

    override fun getFamilyName(): @IntentionFamilyName String =
        KotlinBundle.message("fix.companion.member.remove.receiver.family")
}
