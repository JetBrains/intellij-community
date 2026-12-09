// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.navigation

import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.search.ideaExtensions.KotlinImportAliasGotoDeclarationHandler
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtImportAlias
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class GotoImportAliasTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun `test multi declarations`() {
        myFixture.configureByText(
            "dummy.kt",
            """
            package c

            import c.a
            import c.a as b<caret>

            fun a() = Unit
            fun a(i: Int) = Unit

            fun test() {
                a()
                b()
            }
        """.trimIndent(),
        )

        val elementAtCaret = runReadAction { myFixture.elementAtCaret }
        val result = runReadAction {
            KotlinImportAliasGotoDeclarationHandler().getGotoDeclarationTargets(
                (elementAtCaret as KtImportAlias).nameIdentifier,
                myFixture.caretOffset,
                myFixture.editor,
            )
        }

        assertEquals(2, result?.size)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}