// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.completion.test

import com.intellij.codeInsight.completion.PlainPrefixMatcher
import com.intellij.codeInsight.completion.PlainTextSymbolCompletionContributorEP
import com.intellij.codeInsight.completion.PrefixMatcher
import com.intellij.openapi.application.runReadAction
import com.intellij.psi.PsiFile
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

@TestApplication
class KotlinPlainTextSymbolCompletionContributorTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testBasics() {
        myFixture.configureByText(
            "Test.kt", """class MyClass(val param1: Int, val param2: String, param3: String) {
                |  fun method1() {}
                |  object Xyz {}
                |}
                |object MyObject {
                |  fun objectMethod() {}
                |}
                |fun myFunction() {}
                |""".trimMargin()
        )
        val file = myFixture.file
        checkCompletion(file, "MyC", 1, "MyClass")
        checkCompletion(file, "M", 1, "MyClass", "method1", "param1", "param2", "MyObject", "objectMethod", "myFunction")
        checkCompletion(file, "MyClass.", 0, "MyClass.method1", "MyClass.Xyz", "MyClass.param1", "MyClass.param2")
        checkCompletion(file, "MyClass::", 0, "MyClass::method1", "MyClass::param1", "MyClass::param2")
        checkCompletion(file, "MyClass#", 0, "MyClass#method1", "MyClass#param1", "MyClass#param2")
        checkCompletion(file, "MyObject.", 0, "MyObject.objectMethod")
    }

    private fun checkCompletion(file: PsiFile, prefix: String, invocationCount: Int, vararg expected: String) {
        val contributor = PlainTextSymbolCompletionContributorEP.forLanguage(KotlinLanguage.INSTANCE)
        assertNotNull(contributor)
        val matcher: PrefixMatcher = PlainPrefixMatcher(prefix)
        val lookupStrings = runReadAction {
            val options = contributor!!.getLookupElements(file, invocationCount, prefix)
            options.filter { element -> matcher.prefixMatches(element) }
                .map { element -> element.lookupString }
                .toList()
        }
        assertEquals(
            listOf(*expected),
            lookupStrings
        )
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
