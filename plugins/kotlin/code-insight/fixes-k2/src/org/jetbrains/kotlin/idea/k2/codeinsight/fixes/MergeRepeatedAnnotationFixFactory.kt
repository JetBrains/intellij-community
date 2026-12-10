// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeinsight.fixes

import com.intellij.codeInspection.util.IntentionFamilyName
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcommand.Presentation
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.createSmartPointer
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.fir.diagnostics.KaFirDiagnostic
import org.jetbrains.kotlin.analysis.api.scopes.memberScope
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.types.expandedSymbol
import org.jetbrains.kotlin.analysis.api.types.type
import org.jetbrains.kotlin.idea.base.psi.appendValueArgument
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.intentions.KotlinPsiUpdateModCommandAction
import org.jetbrains.kotlin.idea.codeinsight.api.applicators.fixes.KotlinQuickFixFactory
import org.jetbrains.kotlin.psi.KtAnnotated
import org.jetbrains.kotlin.psi.KtAnnotation
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

/**
 * The fix for a repeated non-repeatable annotation whose only parameter is a `vararg`, such as `@OptIn` or `@Suppress`.
 * The fix adds the arguments of the repeated entry to the first entry of the same annotation, and deletes the repeated entry.
 */
internal object MergeRepeatedAnnotationFixFactory {

    val repeatedAnnotation = KotlinQuickFixFactory.ModCommandBased { diagnostic: KaFirDiagnostic.RepeatedAnnotation ->
        val entry = diagnostic.psi as? KtAnnotationEntry ?: return@ModCommandBased emptyList()
        val target = findTargetEntry(entry) ?: return@ModCommandBased emptyList()
        val name = entry.shortName?.asString() ?: return@ModCommandBased emptyList()
        listOf(MergeRepeatedAnnotationFix(entry, ElementContext(target.createSmartPointer(), name)))
    }

    /**
     * Gives the first entry of the same annotation with the same use-site target as [entry],
     * when the annotation has only one parameter and this parameter is a `vararg`.
     */
    context(_: KaSession)
    private fun findTargetEntry(entry: KtAnnotationEntry): KtAnnotationEntry? {
        if (!entry.hasOnlyPositionalArguments()) return null
        val annotationClass = entry.annotationClass() ?: return null
        if (annotationClass.classKind != KaClassKind.ANNOTATION_CLASS) return null
        val constructor = annotationClass.memberScope.constructors.singleOrNull() ?: return null
        if (constructor.valueParameters.singleOrNull()?.isVararg != true) return null
        val owner = entry.getStrictParentOfType<KtAnnotated>() ?: return null
        val useSiteTarget = entry.useSiteTarget?.getAnnotationUseSiteTarget()
        return owner.annotationEntries
            .takeWhile { it != entry }
            .firstOrNull {
                it.useSiteTarget?.getAnnotationUseSiteTarget() == useSiteTarget &&
                        it.hasOnlyPositionalArguments() &&
                        it.annotationClass() == annotationClass
            }
    }

    context(_: KaSession)
    private fun KtAnnotationEntry.annotationClass(): KaNamedClassSymbol? =
        typeReference?.type?.expandedSymbol as? KaNamedClassSymbol

    private fun KtAnnotationEntry.hasOnlyPositionalArguments(): Boolean =
        valueArguments.none { it.isNamed() }

    private data class ElementContext(
        val target: SmartPsiElementPointer<KtAnnotationEntry>,
        val annotationName: String,
    )

    private class MergeRepeatedAnnotationFix(
        element: KtAnnotationEntry,
        elementContext: ElementContext,
    ) : KotlinPsiUpdateModCommandAction.ElementBased<KtAnnotationEntry, ElementContext>(element, elementContext) {

        override fun getFamilyName(): @IntentionFamilyName String =
            KotlinBundle.message("fix.merge.repeated.annotations.family")

        override fun getActionPresentation(context: ActionContext, element: KtAnnotationEntry): Presentation =
            Presentation.of(KotlinBundle.message("fix.merge.repeated.annotations.text", getElementContext(context, element).annotationName))

        override fun invoke(
            actionContext: ActionContext,
            element: KtAnnotationEntry,
            elementContext: ElementContext,
            updater: ModPsiUpdater,
        ) {
            val target = updater.getWritable(elementContext.target.element) ?: return
            val psiFactory = KtPsiFactory(element.project)
            val existingArguments = target.valueArguments.mapTo(HashSet()) { it.asElement().text.withoutWhitespace() }
            for (argument in element.valueArguments) {
                val text = argument.asElement().text
                if (!existingArguments.add(text.withoutWhitespace())) continue
                val newArgument = psiFactory.createArgument(text)
                val argumentList = target.valueArgumentList
                if (argumentList != null) {
                    argumentList.appendValueArgument(newArgument)
                } else {
                    target.add(psiFactory.createCallArguments("(${newArgument.text})"))
                }
            }
            val group = element.parent as? KtAnnotation
            if (group != null && group.entries.size == 1) group.delete() else element.delete()
        }

        private fun String.withoutWhitespace(): String = filterNot { it.isWhitespace() }
    }
}
