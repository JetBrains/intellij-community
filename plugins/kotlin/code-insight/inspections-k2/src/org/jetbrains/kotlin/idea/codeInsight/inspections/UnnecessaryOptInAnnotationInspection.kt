// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeInsight.inspections

import com.intellij.codeInspection.InspectionManager
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcommand.PsiUpdateModCommandQuickFix
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.util.parentOfType
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotationValue
import org.jetbrains.kotlin.analysis.api.evaluation.evaluateAsAnnotationValue
import org.jetbrains.kotlin.analysis.api.types.classId
import org.jetbrains.kotlin.analysis.api.types.type
import org.jetbrains.kotlin.config.AnalysisFlags
import org.jetbrains.kotlin.idea.base.projectStructure.languageVersionSettings
import org.jetbrains.kotlin.idea.base.psi.KotlinPsiHeuristics
import org.jetbrains.kotlin.idea.base.psi.deleteValueArgument
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.base.util.names.FqNames
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.inspections.KotlinApplicableInspectionBase
import org.jetbrains.kotlin.idea.codeinsight.api.applicators.ApplicabilityRange
import org.jetbrains.kotlin.idea.codeinsights.impl.base.collectUsedOptInMarkers
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtAnnotated
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtClassLiteralExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtVisitor
import org.jetbrains.kotlin.psi.annotationEntryVisitor
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.jetbrains.kotlin.resolve.checkers.OptInNames

private val OLD_USE_EXPERIMENTAL_CLASS_ID = ClassId.topLevel(FqNames.OptInFqNames.OLD_USE_EXPERIMENTAL_FQ_NAME)
private val OPT_IN_SHORT_NAMES = FqNames.OptInFqNames.OPT_IN_FQ_NAMES.map { it.shortName().asString() }.toSet()

internal class UnnecessaryOptInAnnotationInspection :
    KotlinApplicableInspectionBase<KtAnnotationEntry, UnnecessaryOptInAnnotationInspection.Context>() {

    internal data class Context(
        val unusedMarkers: List<UnusedMarker>,
        val allRedundant: Boolean,
    )

    internal data class UnusedMarker(
        val expression: KtClassLiteralExpression,
        val classId: ClassId,
    )

    override fun isApplicableByPsi(element: KtAnnotationEntry): Boolean = element.valueArguments.isNotEmpty()

    override fun getApplicableRanges(element: KtAnnotationEntry): List<TextRange> = ApplicabilityRange.self(element)

    context(session: KaSession)
    override fun prepareContext(element: KtAnnotationEntry): Context? {
        val annotationType = element.typeReference?.type ?: return null
        val isOptIn = annotationType.classId == OptInNames.OPT_IN_CLASS_ID
                || annotationType.classId == OLD_USE_EXPERIMENTAL_CLASS_ID
        if (!isOptIn) return null

        val annotationEntryArguments = element.valueArguments
        val resolvedMarkers = mutableListOf<UnusedMarker>()
        for (arg in annotationEntryArguments) {
            val argumentExpression = arg.getArgumentExpression() as? KtClassLiteralExpression ?: continue
            val annotationValue = argumentExpression.evaluateAsAnnotationValue()
            val classId = (annotationValue as? KaAnnotationValue.ClassLiteralValue)?.classId ?: continue
            resolvedMarkers.add(UnusedMarker(argumentExpression, classId))
        }

        val owner = element.getStrictParentOfType<KtAnnotated>() ?: return null
        val usedMarkers = collectUsedOptInMarkers(owner)

        val moduleOptIns = element.languageVersionSettings.getFlag(AnalysisFlags.optIn)
        val unusedMarkers = resolvedMarkers.filter { it.classId.asFqNameString() in moduleOptIns || it.classId !in usedMarkers }
        if (unusedMarkers.isEmpty()) return null

        return Context(unusedMarkers, allRedundant = annotationEntryArguments.size == unusedMarkers.size)
    }

    override fun InspectionManager.createProblemDescriptor(
        element: KtAnnotationEntry,
        context: Context,
        rangeInElement: TextRange?,
        onTheFly: Boolean,
    ): ProblemDescriptor = createProblemDescriptor(
        element, rangeInElement,
        KotlinBundle.message("inspection.unnecessary.opt_in.redundant.annotation"),
        ProblemHighlightType.GENERIC_ERROR_OR_WARNING, onTheFly,
        RemoveAnnotationArgumentOrEntireEntry(),
    )

    override fun registerProblem(
        ranges: List<TextRange>,
        holder: ProblemsHolder,
        element: KtAnnotationEntry,
        context: Context,
        isOnTheFly: Boolean,
    ) {
        if (context.allRedundant) {
            super.registerProblem(ranges, holder, element, context, isOnTheFly)
        } else {
            context.unusedMarkers.forEach { marker ->
                holder.registerProblem(
                    marker.expression,
                    KotlinBundle.message(
                        "inspection.unnecessary.opt_in.redundant.marker",
                        marker.classId.shortClassName.asString()
                    ),
                    RemoveAnnotationArgumentOrEntireEntry(),
                )
            }
        }
    }

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): KtVisitor<*, *> {
        val file = holder.file
        val optInAliases = if (file is KtFile) KotlinPsiHeuristics.getImportAliases(file, OPT_IN_SHORT_NAMES) else emptySet()

        return annotationEntryVisitor { annotationEntry ->
            val entryShortName = annotationEntry.shortName?.asString()
            if (entryShortName != null && entryShortName !in OPT_IN_SHORT_NAMES && entryShortName !in optInAliases)
                return@annotationEntryVisitor

            visitTargetElement(annotationEntry, holder, isOnTheFly)
        }
    }
}

private class RemoveAnnotationArgumentOrEntireEntry : PsiUpdateModCommandQuickFix() {
    override fun getFamilyName(): String = KotlinBundle.message("inspection.unnecessary.opt_in.remove.marker.fix.family.name")

    override fun applyFix(project: Project, element: PsiElement, updater: ModPsiUpdater) {
        if (element is KtAnnotationEntry) {
            element.delete()
            return
        }
        val valueArgument = element.parentOfType<KtValueArgument>() ?: return
        val annotationEntry = valueArgument.parentOfType<KtAnnotationEntry>() ?: return
        if (annotationEntry.valueArguments.size == 1) {
            annotationEntry.delete()
        } else {
            annotationEntry.valueArgumentList?.deleteValueArgument(valueArgument)
        }
    }
}
