// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.search

import com.intellij.openapi.application.runReadAction
import com.intellij.psi.search.PsiTodoSearchHelper
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.test.KotlinLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
@TestRoot("idea/tests")
@TestMetadata("testData/search/todo")
class TodoSearchTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = KotlinLightProjectDescriptor.INSTANCE)

    @Test
    fun testTodoCall() {
        val file = myFixture.configureByFile("todoCall.kt")
        val actualItems = runReadAction {
            val todoItems = PsiTodoSearchHelper.getInstance(myFixture.project).findTodoItems(file)
            todoItems.map { it.textRange.substring(it.file.text) }
        }

        assertThat(
            listOf(
                "TODO(\"Fix me\")",
                "TODO()",
                "TODO(\"Fix me in lambda\")"
            ).sorted()
        ).containsExactlyElementsOf(
            actualItems.sorted()
        )
    }

    @Test
    fun testTodoDef() {
        val file = myFixture.configureByFile("todoDecl.kt")
        assertEquals(0, runReadAction { PsiTodoSearchHelper.getInstance(myFixture.project).getTodoItemsCount(file) })
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinLightProjectDescriptor.INSTANCE)
    }
}
