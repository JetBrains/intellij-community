// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.editor

import com.intellij.codeInsight.highlighting.BraceMatchingUtil
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class KotlinBraceMatcherTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testGenericsWithInOutModifiers(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doBraceMatchingTest("class A<caret><in T, out F, *>")
    }

    @Test
    fun testGenericsWithComplexParameters(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doBraceMatchingTest("class A<caret><T : List<@Ann(B::class) Int>>")
    }

    private suspend fun doBraceMatchingTest(text: String) {
        myFixture.configureByText("a.kt", text.trimMargin())

        val matched = withContext(Dispatchers.EDT) {
            val editor = myFixture.editor
            val iterator = editor.highlighter.createIterator(editor.caretModel.offset)
            BraceMatchingUtil.matchBrace(editor.document.charsSequence, myFixture.file.fileType, iterator, true)
        }
        assertTrue(matched)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
