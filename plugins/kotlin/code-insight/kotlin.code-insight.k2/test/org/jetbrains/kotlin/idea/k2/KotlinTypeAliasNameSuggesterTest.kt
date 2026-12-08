// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2

import com.intellij.openapi.application.runReadAction
import com.intellij.psi.util.findParentOfType
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.idea.artifacts.KotlinJvmLightProjectDescriptor
import org.jetbrains.kotlin.idea.base.codeInsight.KotlinNameSuggester
import org.jetbrains.kotlin.idea.base.codeInsight.KotlinNameSuggester.Case
import org.jetbrains.kotlin.psi.KtFunction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class KotlinTypeAliasNameSuggesterTest {
    private val myFixture by lightJavaCodeInsightFixture(projectFixture)

    @Test
    fun testSimple(): Unit = test("String", "StringAlias")
    @Test
    fun testNullable(): Unit = test("String?", "NullableString")
    @Test
    fun testFullyQualified(): Unit = test("java.lang.String", "StringAlias")
    @Test
    fun testStringList(): Unit = test("List<String>", "ListOfString")
    @Test
    fun testFunctionType(): Unit = test("(String) -> Int", "StringToInt")
    @Test
    fun testComplexFunctionType(): Unit = test("(String, List<Int>?) -> Boolean", "StringNullableListOfIntPredicate")

    private fun test(typeText: String, expectedName: String) {
        val fileText = "fun test<caret>(param: $typeText) {}"
        val file = myFixture.configureByText("file.kt", fileText)

        runReadAction {
            val targetDeclaration = file.findElementAt(myFixture.caretOffset)!!.findParentOfType<KtFunction>()!!
            val targetTypeElement = targetDeclaration.valueParameters.single().typeReference!!.typeElement!!

            analyze(targetDeclaration) {
                with(KotlinNameSuggester(Case.PASCAL)) {
                    val actualName = suggestTypeAliasName(targetTypeElement)
                    assertEquals(expectedName, actualName)
                }
            }
        }
    }

    companion object {
        private val projectFixture = lightJavaProjectFixture(KotlinJvmLightProjectDescriptor.DEFAULT)
    }
}