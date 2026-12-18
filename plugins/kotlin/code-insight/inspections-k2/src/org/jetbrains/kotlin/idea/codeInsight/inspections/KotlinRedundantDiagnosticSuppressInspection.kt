// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeInsight.inspections

import com.intellij.codeInspection.InspectionManager
import com.intellij.codeInspection.InspectionsBundle
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.openapi.util.TextRange
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.diagnostics.KaDiagnosticCheckerKind
import org.jetbrains.kotlin.analysis.api.diagnostics.diagnostics
import org.jetbrains.kotlin.idea.base.psi.KotlinPsiHeuristics
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.inspections.KotlinApplicableInspectionBase
import org.jetbrains.kotlin.idea.codeinsight.api.applicators.ApplicabilityRange
import org.jetbrains.kotlin.idea.inspections.suppress.KotlinInspectionSuppressor
import org.jetbrains.kotlin.idea.statistics.compilationError.isKotlinFirDiagnosticId
import org.jetbrains.kotlin.psi.KtAnnotated
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtVisitorVoid
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

internal class KotlinRedundantDiagnosticSuppressInspection : KotlinApplicableInspectionBase<KtAnnotationEntry, String>() {

    private val suppressionDetector = KotlinInspectionSuppressor()

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean) = object : KtVisitorVoid() {
        override fun visitAnnotationEntry(annotationEntry: KtAnnotationEntry) {
            visitTargetElement(annotationEntry, holder, isOnTheFly)
        }
    }

    override fun InspectionManager.createProblemDescriptor(
        element: KtAnnotationEntry,
        context: String,
        rangeInElement: TextRange?,
        onTheFly: Boolean
    ): ProblemDescriptor = createProblemDescriptor(
        element,
        rangeInElement,
        InspectionsBundle.message("inspection.redundant.suppression.description"),
        ProblemHighlightType.GENERIC_ERROR_OR_WARNING,
        onTheFly,
        suppressionDetector.createRemoveRedundantSuppressionFix(context)
    )

    override fun getApplicableRanges(element: KtAnnotationEntry) = ApplicabilityRange.self(element)

    override fun isApplicableByPsi(element: KtAnnotationEntry): Boolean {
        val annotated = element.getStrictParentOfType<KtAnnotated>() ?: return false
        return KotlinPsiHeuristics.findSuppressAnnotation(annotated) == element
    }

    @OptIn(KaExperimentalApi::class)
    context(session: KaSession)
    override fun prepareContext(element: KtAnnotationEntry): String? {
        val annotated = element.getStrictParentOfType<KtAnnotated>() ?: return null
        val file = element.containingKtFile

        val suppressedIds = suppressionDetector.suppressionIds(annotated)
        if (suppressedIds.isEmpty()) return null

        val diagnostics = file.diagnostics()
            .withCheckers(KaDiagnosticCheckerKind.COMMON, KaDiagnosticCheckerKind.EXTENDED)
            .includingSuppressed(true)
        val diagnosticsByName = diagnostics.groupBy { it.factoryName.lowercase() }

        for (id in suppressedIds) {
            // Do not report the aggregate "warnings" suppression as redundant.
            if (id.equals("warnings", ignoreCase = true)) continue
            // Some compiler diagnostic IDs from K1, such as UNUSED_PARAMETER, are handled by IDE inspections in K2.
            if (!isKotlinFirDiagnosticId(id)) continue

            val matchingDiagnostics = diagnosticsByName[id.lowercase()] ?: return id
            if (matchingDiagnostics.none { diagnostic ->
                    suppressionDetector.isSuppressionFor(annotated, diagnostic.psi, id)
                }) {
                return id
            }
        }
        return null
    }
}
