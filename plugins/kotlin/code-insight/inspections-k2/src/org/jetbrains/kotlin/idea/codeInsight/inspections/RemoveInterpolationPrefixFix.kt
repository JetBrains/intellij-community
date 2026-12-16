// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeInsight.inspections

import com.intellij.codeInspection.util.IntentionFamilyName
import com.intellij.modcommand.ModPsiUpdater
import com.intellij.openapi.project.Project
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.inspections.KotlinModCommandQuickFix
import org.jetbrains.kotlin.idea.codeinsights.impl.base.convertToStringWithoutPrefix
import org.jetbrains.kotlin.idea.codeinsights.impl.base.simplifyDollarEntries
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtStringTemplateExpression

/**
 * Removes the interpolation prefix of a string, and changes the content of the string to keep its value.
 *
 * [ConvertFromMultiDollarToRegularStringInspection] and
 * [org.jetbrains.kotlin.idea.codeInsight.inspections.diagnosticBased.RedundantInterpolationPrefixInspection] share this fix.
 * Then the editor shows one item for both.
 */
internal object RemoveInterpolationPrefixFix : KotlinModCommandQuickFix<KtElement>() {
    override fun getFamilyName(): @IntentionFamilyName String =
        KotlinBundle.message("inspection.remove.interpolation.prefix.quick.fix.text")

    override fun applyFix(project: Project, element: KtElement, updater: ModPsiUpdater) {
        if (element !is KtStringTemplateExpression || element.interpolationPrefix == null) return
        simplifyDollarEntries(convertToStringWithoutPrefix(element))
    }
}
