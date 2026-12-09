// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.highlighting

import com.intellij.codeInsight.daemon.impl.HighlightInfoType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.psi.PsiElement
import com.intellij.testFramework.junit5.TestDisposable
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.KaSimpleCall
import org.jetbrains.kotlin.analysis.api.resolution.KaSimpleOrMultiCall
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.idea.highlighter.KotlinHighlightInfoTypeSemanticNames
import org.jetbrains.kotlin.idea.highlighting.KotlinCallHighlighterExtension
import org.junit.jupiter.api.BeforeEach

object KotlinCallHighlighterExtensionForTest : KotlinCallHighlighterExtension {
    private enum class HighlightType(val annotationName: String) {
        SUSPEND("MySuspend"),
        DYNAMIC("MyDynamic"),
        EXTENSION("MyExtension"),
    }

    context(session: KaSession)
    override fun highlightCall(elementToHighlight: PsiElement, call: KaSimpleOrMultiCall): HighlightInfoType? {
        if (call !is KaSimpleCall<*, *>) return null

        val annotations = call.symbol.annotations +
                (call.dispatchReceiver?.type?.annotations ?: emptyList())
        val highlightType = annotations.firstNotNullOfOrNull { annotation ->
            HighlightType.entries.singleOrNull { it.annotationName == annotation.classId?.shortClassName?.asString() }
        } ?: return null
        return when (highlightType) {
            HighlightType.SUSPEND -> KotlinHighlightInfoTypeSemanticNames.SUSPEND_FUNCTION_CALL
            HighlightType.DYNAMIC -> KotlinHighlightInfoTypeSemanticNames.DYNAMIC_FUNCTION_CALL
            HighlightType.EXTENSION -> KotlinHighlightInfoTypeSemanticNames.EXTENSION_FUNCTION_CALL
        }
    }
}

abstract class AbstractK2HighlightingMetaInfoWithExtensionTest : AbstractK2HighlightingMetaInfoTest() {
    @TestDisposable
    lateinit var disposable: Disposable

    @BeforeEach
    fun registerCallHighlighterExtension() {
        ApplicationManager.getApplication().extensionArea.getExtensionPoint(KotlinCallHighlighterExtension.EP_NAME)
            .registerExtension(KotlinCallHighlighterExtensionForTest, disposable)
    }
}