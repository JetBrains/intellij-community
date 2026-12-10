// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeinsight.fixes

import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModPsiUpdater
import org.jetbrains.kotlin.analysis.api.fir.diagnostics.KaFirDiagnostic
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.codeinsight.api.applicable.intentions.KotlinPsiUpdateModCommandAction
import org.jetbrains.kotlin.idea.codeinsight.api.applicators.fixes.KotlinQuickFixFactory
import org.jetbrains.kotlin.idea.codeinsight.api.classic.quickfixes.CleanupFix
import org.jetbrains.kotlin.idea.codeinsight.utils.deleteJvmInlineAnnotation
import org.jetbrains.kotlin.psi.KtAnnotationEntry

/**
 * Removes the `@JvmInline` annotation of an `inline value class`, and its import when no other code uses it.
 * Code Cleanup also applies the fix.
 */
internal object RemoveRedundantJvmInlineAnnotationFixFactory {
    val redundantJvmInline: KotlinQuickFixFactory.ModCommandBased<KaFirDiagnostic.RedundantJvmInline> =
        KotlinQuickFixFactory.ModCommandBased { diagnostic: KaFirDiagnostic.RedundantJvmInline ->
            val annotationEntry = diagnostic.psi as? KtAnnotationEntry ?: return@ModCommandBased emptyList()
            listOf(RemoveRedundantJvmInlineAnnotationFix(annotationEntry))
        }

    private class RemoveRedundantJvmInlineAnnotationFix(element: KtAnnotationEntry) :
        KotlinPsiUpdateModCommandAction.ElementContextless<KtAnnotationEntry>(element), CleanupFix.ModCommand {

        override fun getFamilyName(): String = KotlinBundle.message("remove.redundant.jvminline.annotation")

        override fun invoke(context: ActionContext, element: KtAnnotationEntry, updater: ModPsiUpdater) {
            element.deleteJvmInlineAnnotation()
        }
    }
}
