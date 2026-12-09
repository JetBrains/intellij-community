// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.findUsages

import com.intellij.codeInsight.highlighting.ReadWriteAccessDetector
import com.intellij.codeInsight.highlighting.ReadWriteUtil
import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class KotlinFindUsagesReadAccessTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testKotlinReadWriteAccessFromJava() {
        myFixture.addFileToProject("Foo.kt", "class Foo { var p = 0 }")
        myFixture.configureByText("Bar.java", """class Bar {
            | void foo(Foo foo) {
            |   foo.<caret>p = 42;
            | }
            |}""".trimMargin())
        assertWriteAccess()
    }

    @Test
    fun testJavaReadWriteAccessFromKotlin() {
        myFixture.addFileToProject("Foo.java", "class Foo { public Int p = 0; }")
        myFixture.configureByText("Bar.kt", """class Bar {
            | fun foo(foo: Foo) {
            |   foo.<caret>p = 42;
            | }
            |}""".trimMargin())
        assertWriteAccess()
    }

    private fun assertWriteAccess() {
        val primaryElement = runReadAction { myFixture.elementAtCaret }
        val access = runReadAction {
            val element = myFixture.file.findElementAt(myFixture.caretOffset)!!.parent
            ReadWriteUtil.getReadWriteAccess(arrayOf(primaryElement), element)
        }
        assertEquals(ReadWriteAccessDetector.Access.Write, access)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
