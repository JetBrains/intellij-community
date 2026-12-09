// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.completion.commands

import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

@TestApplication
@RegistryKey(key = "ide.completion.command.enabled", value = "false")
@RegistryKey(key = "ide.completion.command.force.enabled", value = "true")
class K2CommandCompletionQuickDocumentationTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testClass() {
        myFixture.configureByText(
            "x.kt", """
        class A.<caret> { 
            fun foo(a: String) {
                var b = a
            } 
        }
      """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        assertNotNull(elements.firstOrNull() { element -> element.lookupString.contains("Quick Documentation", ignoreCase = true) })
    }

    @Test
    fun testReference() {
        myFixture.configureByText(
            "x.kt", """
        class A { 
            fun foo(a: String) {
                print.<caret>(a)
            }
             
            fun print(a: String) {
                var b = a
            }
        }
      """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        assertNotNull(elements.firstOrNull() { element -> element.lookupString.contains("Quick Documentation", ignoreCase = true) })
    }

    @Test
    fun testNoLocalVariable() {
        myFixture.configureByText(
            "x.kt", """
        class A { 
            fun foo() {
                val a.<caret> = "1"
                print(a)
            } 
        }
      """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        assertNull(elements.firstOrNull() { element -> element.lookupString.contains("Quick Documentation", ignoreCase = true) })
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}