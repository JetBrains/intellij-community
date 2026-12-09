// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeinsight.fixes

import org.jetbrains.kotlin.analysis.api.fir.diagnostics.KaFirDiagnostic
import org.jetbrains.kotlin.idea.codeinsight.api.applicators.fixes.KotlinQuickFixFactory
import org.jetbrains.kotlin.idea.quickfix.InlineClassDeprecatedFix
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtModifierListOwner

internal object InlineClassDeprecatedFixFactory {

    val replaceWithValue = KotlinQuickFixFactory.ModCommandBased { diagnostic: KaFirDiagnostic.InlineClassDeprecated ->
        createFixes(diagnostic.psi, diagnostic.replacement)
    }

    val replaceWithValueError = KotlinQuickFixFactory.ModCommandBased { diagnostic: KaFirDiagnostic.InlineClassDeprecatedError ->
        createFixes(diagnostic.psi, diagnostic.replacement)
    }

    /**
     * The compiler gives the replacement by the language features and the platform: `'inline value'`, `'@JvmInline value'` or `'value'`.
     */
    private fun createFixes(element: KtElement, replacement: String): List<InlineClassDeprecatedFix> {
        val modifierListOwner = element as? KtModifierListOwner ?: return emptyList()
        val target = InlineClassDeprecatedFix.Target.entries.firstOrNull { "'${it.text}'" == replacement } ?: return emptyList()
        return listOf(InlineClassDeprecatedFix(modifierListOwner, target))
    }
}
