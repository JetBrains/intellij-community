// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.completion

import com.intellij.codeInsight.lookup.LookupElementPresentation
import com.intellij.openapi.Disposable
import com.intellij.openapi.util.registry.Registry
import com.intellij.testFramework.junit5.RunInEdt
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.test.KotlinLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

/**
 * With `kotlin.k2.completion.render.type.annotations` off, a completion item shows a type as if it had no annotation.
 * The test writes its file in the test, so the test data directory only satisfies the fixture.
 */
@TestApplication
@RunInEdt(writeIntent = true)
@TestRoot("idea/tests")
@TestMetadata("testData/search/references")
class K2CompletionWithoutTypeAnnotationsTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    @TestDisposable
    lateinit var disposable: Disposable

    /** An annotation needs parentheses around a function type. A type without the annotation has them only if it is nullable. */
    @Test
    fun testAnnotatedFunctionTypeHasNoParenthesesOfTheAnnotation() {
        Registry.get("kotlin.k2.completion.render.type.annotations").setValue(false, disposable)
        myFixture.configureByText(
            "x.kt", """
            @Target(AnnotationTarget.TYPE)
            annotation class Marked

            fun markedAction(text: @Marked String, action: @Marked (() -> Unit), other: @Marked (() -> Unit)?, count: Int) {}

            fun markedActor() {}

            fun test() {
                markedAct<caret>
            }
        """.trimIndent()
        )

        val items = myFixture.completeBasic()
        assertNotNull(items, "The two functions give more than one item")
        val tailTexts = items.filter { it.lookupString == "markedAction" }.map { LookupElementPresentation.renderElement(it).tailText }
        assertEquals(listOf("(text: String, action: () -> Unit, other: (() -> Unit)?, count: Int) (<root>)"), tailTexts)
    }

    companion object {
        private val DESCRIPTOR = KotlinLightProjectDescriptor.INSTANCE
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
