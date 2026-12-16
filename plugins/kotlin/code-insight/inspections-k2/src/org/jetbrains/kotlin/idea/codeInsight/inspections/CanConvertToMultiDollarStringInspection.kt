// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.codeInsight.inspections

import com.intellij.codeInspection.InspectionManager
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.openapi.util.TextRange
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.config.LanguageFeature
import org.jetbrains.kotlin.idea.base.projectStructure.languageVersionSettings
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.inspections.KotlinApplicableInspectionBase
import org.jetbrains.kotlin.idea.codeinsights.impl.base.MultiDollarConversionInfo
import org.jetbrains.kotlin.idea.codeinsights.impl.base.findTextRangesInParentForEscapedDollars
import org.jetbrains.kotlin.idea.codeinsights.impl.base.isEscapedDollar
import org.jetbrains.kotlin.idea.codeinsights.impl.base.prepareMultiDollarConversionInfo
import org.jetbrains.kotlin.idea.codeinsights.impl.base.quickFix.ConvertToMultiDollarStringFix
import org.jetbrains.kotlin.idea.migration.MigrationInfo
import org.jetbrains.kotlin.idea.quickfix.migration.MigrationFix
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtVisitor
import org.jetbrains.kotlin.psi.KtVisitorVoid

class CanConvertToMultiDollarStringInspection :
    KotlinApplicableInspectionBase<KtStringTemplateExpression, MultiDollarConversionInfo>(), MigrationFix {

    override fun isApplicableByPsi(element: KtStringTemplateExpression): Boolean =
        element.languageVersionSettings.supportsFeature(LanguageFeature.MultiDollarInterpolation) &&
                element.interpolationPrefix == null

    override fun buildVisitor(
        holder: ProblemsHolder,
        isOnTheFly: Boolean
    ): KtVisitor<*, *> {
        return object : KtVisitorVoid() {
            override fun visitStringTemplateExpression(entry: KtStringTemplateExpression) {
                visitTargetElement(entry, holder, isOnTheFly)
            }
        }
    }

    context(session: KaSession)
    override fun prepareContext(element: KtStringTemplateExpression): MultiDollarConversionInfo? {
        if (!element.entries.any { it.isEscapedDollar() }) return null
        return prepareMultiDollarConversionInfo(element, useFallbackPrefix = false)
    }

    override fun getApplicableRanges(element: KtStringTemplateExpression): List<TextRange> {
        return element.findTextRangesInParentForEscapedDollars(includeUnsafe = true)
    }

    /**
     * The fix is [ConvertToMultiDollarStringFix], as the intention, so the editor shows one item for the fix and the intention.
     */
    override fun InspectionManager.createProblemDescriptor(
        element: KtStringTemplateExpression,
        context: MultiDollarConversionInfo,
        rangeInElement: TextRange?,
        onTheFly: Boolean,
    ): ProblemDescriptor = createProblemDescriptor(
        element,
        rangeInElement,
        KotlinBundle.message("inspection.can.convert.to.multi.dollar.string.problem.description"),
        ProblemHighlightType.GENERIC_ERROR_OR_WARNING,
        onTheFly,
        LocalQuickFix.from(ConvertToMultiDollarStringFix()) ?: error("unable to convert ConvertToMultiDollarStringFix"),
    )

    override fun isApplicable(migrationInfo: MigrationInfo): Boolean {
        val sinceVersion = LanguageFeature.MultiDollarInterpolation.sinceVersion ?: return false
        return migrationInfo.oldLanguageVersion < sinceVersion &&
                migrationInfo.newLanguageVersion >= sinceVersion
    }
}
