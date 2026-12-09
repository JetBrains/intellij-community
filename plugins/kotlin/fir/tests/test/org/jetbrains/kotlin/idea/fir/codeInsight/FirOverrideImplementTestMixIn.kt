// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.codeInsight

import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.markers.KaNamedSymbol
import org.jetbrains.kotlin.analysis.api.symbols.pointers.restoreSymbol
import org.jetbrains.kotlin.idea.codeInsight.OverrideImplementTestMixIn
import org.jetbrains.kotlin.idea.core.overrideImplement.AbstractGenerateMembersHandler
import org.jetbrains.kotlin.idea.core.overrideImplement.KtClassMember
import org.jetbrains.kotlin.idea.core.overrideImplement.KtImplementMembersHandler
import org.jetbrains.kotlin.idea.core.overrideImplement.KtOverrideMembersHandler
import org.jetbrains.kotlin.name.StandardClassIds
import org.jetbrains.kotlin.psi.KtClassOrObject

/**
 * The K2 handlers and member names of [org.jetbrains.kotlin.idea.codeInsight.KotlinOverrideImplementTester].
 * Call the member name functions in a read action.
 */
internal object FirOverrideImplementTestMixIn : OverrideImplementTestMixIn<KtClassMember> {
    override fun createImplementMembersHandler(): AbstractGenerateMembersHandler<KtClassMember> = KtImplementMembersHandler()

    override fun createOverrideMembersHandler(): AbstractGenerateMembersHandler<KtClassMember> = KtOverrideMembersHandler()

    @OptIn(KaAllowAnalysisOnEdt::class)
    override fun isMemberOfAny(parentClass: KtClassOrObject, chooserObject: KtClassMember): Boolean = allowAnalysisOnEdt {
        analyze(parentClass) {
            val symbol = chooserObject.memberInfo.symbolPointer.restoreSymbol() ?: return false
            symbol.callableId?.classId == StandardClassIds.Any
        }
    }

    @OptIn(KaAllowAnalysisOnEdt::class)
    override fun getMemberName(parentClass: KtClassOrObject, chooserObject: KtClassMember): String = allowAnalysisOnEdt {
        analyze(parentClass) {
            (chooserObject.memberInfo.symbolPointer.restoreSymbol() as? KaNamedSymbol)?.name?.asString() ?: ""
        }
    }

    @OptIn(KaAllowAnalysisOnEdt::class)
    override fun getContainingClassName(parentClass: KtClassOrObject, chooserObject: KtClassMember): String = allowAnalysisOnEdt {
        analyze(parentClass) {
            chooserObject.memberInfo.symbolPointer.restoreSymbol()?.callableId?.classId?.shortClassName?.asString() ?: ""
        }
    }
}