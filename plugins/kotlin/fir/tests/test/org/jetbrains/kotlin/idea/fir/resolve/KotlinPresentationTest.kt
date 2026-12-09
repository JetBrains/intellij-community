// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.resolve

import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.refactoring.chooseContainer.popupPresentationProvider
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class KotlinPresentationTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testFunctionPresentation() {
        val file = myFixture.configureByText("a.kt", "fun <T> (() -> kotlin.Boolean).foo(p: T.() -> kotlin.Boolean) {}") as KtFile
        val presentableText = runReadAction {
            val function = file.declarations[0] as KtFunction
            function.presentation!!.presentableText
        }
        assertEquals("(() -> kotlin.Boolean).foo(T.() -> kotlin.Boolean)", presentableText)
    }

    @Test
    fun testTruncatedPopupsPresentation() {
        val file = myFixture.configureByText("a.kt", "fun String.main(a: kotlin.Int, vararg b: String) {}"
        ) as KtFile
        val presentableText = runReadAction {
            val function = file.declarations[0] as KtFunction
            val targetPresentation = popupPresentationProvider().getPresentation(function)
            targetPresentation.presentableText
        }
        assertEquals("fun String.main(a: kotlin.Int, vararg b: String)", presentableText)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
