// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeinsight.fixes

import org.jetbrains.kotlin.analysis.api.fir.diagnostics.KaFirDiagnostic
import org.jetbrains.kotlin.idea.codeinsight.api.applicators.fixes.KotlinQuickFixFactory
import org.jetbrains.kotlin.idea.quickfix.AddInlineModifierToValueClassFix
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtElement

/**
 * Adds the `inline` modifier to a single-field `value class` without `inline` or `@JvmInline`.
 * The class keeps its inline semantics when full value classes become the default.
 */
internal object AddInlineModifierToValueClassFixFactories {

    val inlineValueClassWithoutExplicitInlineErrorFactory =
        KotlinQuickFixFactory.ModCommandBased { diagnostic: KaFirDiagnostic.InlineValueClassWithoutExplicitInlineError ->
            createFixes(diagnostic.psi)
        }

    val inlineValueClassWithoutExplicitInlineWarningFactory =
        KotlinQuickFixFactory.ModCommandBased { diagnostic: KaFirDiagnostic.InlineValueClassWithoutExplicitInlineWarning ->
            createFixes(diagnostic.psi)
        }

    private fun createFixes(element: KtElement): List<AddInlineModifierToValueClassFix> {
        val klass = element as? KtClass ?: return emptyList()
        return listOf(AddInlineModifierToValueClassFix.create(klass, replaceJvmInline = false))
    }
}
