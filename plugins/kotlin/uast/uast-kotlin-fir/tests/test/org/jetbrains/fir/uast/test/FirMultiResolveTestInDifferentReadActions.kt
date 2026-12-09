// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.fir.uast.test

import com.intellij.openapi.application.runReadAction
import com.intellij.platform.uast.testFramework.env.findElementByTextFromPsi
import com.intellij.psi.util.startOffset
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.asJava.elements.KtLightMethod
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.UMultiResolvable
import org.jetbrains.uast.UastFacade
import org.jetbrains.uast.test.common.kotlin.orFail
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class FirMultiResolveTestInDifferentReadActions {
    companion object {
        private val projectFixture = kotlinProjectFixture()
    }

    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    // see https://youtrack.jetbrains.com/issue/KT-60539
    @Test
    fun testMultiResolveFromDifferentReadAction(){
        myFixture.configureByText(
            "test.kt", """
            fun foo(a: String, b: Int) {}
            fun foo(a: Int) {}
            
            fun bar() {
                foo()
            }
            """.trimIndent()
        )
        val foo = runReadAction {
            val uFile = UastFacade.convertElementWithParent(myFixture.file, requiredType = null)!!

            uFile.findElementByTextFromPsi<UCallExpression>("foo()", strict = false)
                .orFail("can't find call `foo`")
        }

        val multiResolveIterable = runReadAction{ (foo as UMultiResolvable).multiResolve() }
        myFixture.project.invalidateAllCachesForUastTests()
        val multiResolvePsi = runReadAction {
            multiResolveIterable.map { it.element!! }
                .toList()
                .sortedBy { it.startOffset } // for stable result ordering
        }

        assertEquals(2, multiResolvePsi.size)
        runReadAction {
            run {
                val result = multiResolvePsi[0] as KtLightMethod
                assertEquals("fun foo(a: String, b: Int) {}", result.originalElement.text)
            }
            run {
                val result = multiResolvePsi[1] as KtLightMethod
                assertEquals("fun foo(a: Int) {}", result.originalElement.text)
            }
        }
    }
}