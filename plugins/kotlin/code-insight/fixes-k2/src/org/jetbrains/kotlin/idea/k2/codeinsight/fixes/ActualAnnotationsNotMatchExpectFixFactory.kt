// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeinsight.fixes

import com.intellij.modcommand.ModCommandAction
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.fir.diagnostics.KaExpectActualAnnotationsIncompatibilityType
import org.jetbrains.kotlin.analysis.api.fir.diagnostics.KaFirDiagnostic
import org.jetbrains.kotlin.analysis.api.resolution.constructor
import org.jetbrains.kotlin.analysis.api.resolution.single
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.resolution.tryResolveCall
import org.jetbrains.kotlin.idea.codeinsight.api.applicators.fixes.KotlinQuickFixFactory
import org.jetbrains.kotlin.idea.quickfix.ActualAnnotationsNotMatchExpectFixFactoryCommon
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtNamedDeclaration

internal object ActualAnnotationsNotMatchExpectFixFactory {

    val factory = KotlinQuickFixFactory.ModCommandBased { diagnostics: KaFirDiagnostic.ActualAnnotationsNotMatchExpect -> createQuickFixes(diagnostics) }

    context(session: KaSession)
    private fun createQuickFixes(diagnostic: KaFirDiagnostic.ActualAnnotationsNotMatchExpect): List<ModCommandAction> {
        val expectAnnotationEntry = diagnostic.incompatibilityType.expectAnnotation.psi as? KtAnnotationEntry
            ?: return emptyList()

        val removeAnnotationFix =
            ActualAnnotationsNotMatchExpectFixFactoryCommon.createRemoveAnnotationFromExpectFix(expectAnnotationEntry)

        return listOfNotNull(removeAnnotationFix) + createCopyAndReplaceAnnotationFixes(diagnostic, expectAnnotationEntry)
    }

    context (_: KaSession)
    private fun createCopyAndReplaceAnnotationFixes(
        diagnostic: KaFirDiagnostic.ActualAnnotationsNotMatchExpect,
        expectAnnotationEntry: KtAnnotationEntry,
    ): List<ModCommandAction> {
        val expectDeclaration = diagnostic.expectSymbol.psi as? KtNamedDeclaration ?: return emptyList()
        val actualDeclaration = diagnostic.actualSymbol.psi as? KtNamedDeclaration ?: return emptyList()
        val actualAnnotationEntry = when (val incompatibilityType = diagnostic.incompatibilityType) {
            is KaExpectActualAnnotationsIncompatibilityType.MissingOnActual -> null
            is KaExpectActualAnnotationsIncompatibilityType.DifferentOnActual -> incompatibilityType.actualAnnotation.psi as? KtAnnotationEntry
        }
        return ActualAnnotationsNotMatchExpectFixFactoryCommon.createCopyAndReplaceAnnotationFixes(
            expectDeclaration,
            actualDeclaration,
            expectAnnotationEntry,
            diagnostic.actualAnnotationTargetSourceElement,
            actualAnnotationEntry,
            annotationClassIdProvider = { expectAnnotationEntry.getAnnotationClassId() }
        )
    }

    context (_: KaSession)
    private fun KtAnnotationEntry.getAnnotationClassId(): ClassId? {
        val resolvedExpectAnnotationCall = tryResolveCall()?.single?.constructor ?: return null
        return resolvedExpectAnnotationCall.symbol.containingClassId
    }
}