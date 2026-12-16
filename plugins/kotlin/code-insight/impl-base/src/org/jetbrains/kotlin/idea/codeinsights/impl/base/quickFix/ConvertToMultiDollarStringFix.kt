// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.codeinsights.impl.base.quickFix

import com.intellij.codeInsight.intention.PriorityAction
import com.intellij.codeInspection.util.IntentionFamilyName
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.modcommand.Presentation
import com.intellij.modcommand.PsiUpdateModCommandAction
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.config.LanguageFeature
import org.jetbrains.kotlin.idea.base.projectStructure.languageVersionSettings
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsights.impl.base.convertToMultiDollarString
import org.jetbrains.kotlin.idea.codeinsights.impl.base.prepareMultiDollarConversionInfo
import org.jetbrains.kotlin.idea.codeinsights.impl.base.simplifyDollarEntries
import org.jetbrains.kotlin.psi.KtStringTemplateExpression

/**
 * Converts a string template to a multi-dollar string.
 * The "Convert to multi-dollar string" intention and the fix of `CanConvertToMultiDollarStringInspection` share this class,
 * so the editor shows one item for both.
 *
 * The action reads only the PSI, so the fix can also run in a batch run on the EDT.
 */
@ApiStatus.Internal
open class ConvertToMultiDollarStringFix :
    PsiUpdateModCommandAction<KtStringTemplateExpression>(KtStringTemplateExpression::class.java) {

    private fun isApplicable(element: KtStringTemplateExpression): Boolean =
        element.interpolationPrefix == null &&
                element.languageVersionSettings.supportsFeature(LanguageFeature.MultiDollarInterpolation)

    override fun getFamilyName(): @IntentionFamilyName String =
        KotlinBundle.message("convert.to.multi.dollar.string")

    override fun getPresentation(context: ActionContext, element: KtStringTemplateExpression): Presentation? =
        if (!isApplicable(element)) {
            null
        } else {
            Presentation.of(familyName).withPriority(PriorityAction.Priority.NORMAL)
        }

    override fun invoke(context: ActionContext, element: KtStringTemplateExpression, updater: ModPsiUpdater) {
        if (!isApplicable(element)) return
        val conversionInfo = prepareMultiDollarConversionInfo(element, useFallbackPrefix = true) ?: return
        val replaced = convertToMultiDollarString(element, conversionInfo)
        simplifyDollarEntries(replaced)
    }
}
