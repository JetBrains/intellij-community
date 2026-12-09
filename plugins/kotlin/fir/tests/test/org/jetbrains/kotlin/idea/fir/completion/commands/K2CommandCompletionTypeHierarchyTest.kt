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
class K2CommandCompletionTypeHierarchyTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testClass() {
        myFixture.configureByText(
            "x.kt", """
        class A <caret>{ 
            fun foo() {
            } 
        }
      """.trimIndent()
        )
        myFixture.type(".")
        val elements = myFixture.completeBasic()
        assertNotNull(elements.firstOrNull() { element -> element.lookupString.contains("Type Hierarchy", ignoreCase = true) })
    }

    @Test
    fun testClassType() {
        myFixture.configureByText(
            "x.kt", """
        class A { 
            fun foo() {
                val x: Int<caret> = 10
            } 
        }
      """.trimIndent()
        )
        myFixture.type(".")
        val elements = myFixture.completeBasic()
        assertNotNull(elements.firstOrNull() { element -> element.lookupString.contains("Type Hierarchy", ignoreCase = true) })
    }

    @Test
    fun testClassTypeBroken() {
        myFixture.configureByText(
            "x.kt", """
        class A { 
            fun foo() {
                val x: Intaaaaaaaaaaaaa<caret> = 10
            } 
        }
      """.trimIndent()
        )
        myFixture.type(".")
        val elements = myFixture.completeBasic()
        assertNull(elements.firstOrNull() { element -> element.lookupString.contains("Type Hierarchy", ignoreCase = true) })
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}