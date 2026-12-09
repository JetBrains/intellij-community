// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.completion.commands

import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

@TestApplication
@RegistryKey(key = "ide.completion.command.enabled", value = "false")
@RegistryKey(key = "ide.completion.command.force.enabled", value = "true")
class K2CommandCompletionSafeDeleteTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testClassIdentifier() {
        myFixture.configureByText(
            "x.kt", """
        class A.<caret> { 
            fun foo(a: String) {
                var b = a
            } 
        }
        
        class B{
            fun bar(){
                var c = A()
            }
        }
      """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        assertNotNull(elements.firstOrNull() { element -> element.lookupString.contains("Safe delete", ignoreCase = true) })
    }

    @Test
    fun testClassEnd() {
        myFixture.configureByText(
            "x.kt", """
        class A { 
            fun foo(a: String) {
                var b = a
            } 
        }.<caret>
        
        
        class B{
            fun bar(){
                var c = A()
            }
        }
      """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        assertNotNull(elements.firstOrNull() { element -> element.lookupString.contains("Safe delete", ignoreCase = true) })
    }

    @Test
    fun testClassReference() {
        myFixture.configureByText(
            "x.kt", """
        class A { 
            fun foo(a: String) {
                var b = a
            } 
        }
        
        
        class B{
            fun bar(){
                var c = A.<caret>()
            }
        }
      """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        assertNotNull(elements.firstOrNull() { element -> element.lookupString.contains("Safe delete", ignoreCase = true) })
    }


    @Test
    fun testMethodIdentifier() {
        myFixture.configureByText(
            "x.kt", """
        class A { 
            fun foo.<caret>(a: String) {
                var b = a
            } 
        }
        
        class B{
            fun bar(){
                var c = A().foo("1")
            }
        }
      """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        assertNotNull(elements.firstOrNull() { element -> element.lookupString.contains("Safe delete", ignoreCase = true) })
    }

    @Test
    fun testMethodEnd() {
        myFixture.configureByText(
            "x.kt", """
        class A { 
            fun foo(a: String) {
                var b = a
            } .<caret>
        }
        
        
        class B{
            fun bar(){
                var c = A().foo("1")
            }
        }
      """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        assertNotNull(elements.firstOrNull() { element -> element.lookupString.contains("Safe delete", ignoreCase = true) })
    }


    @Test
    fun testMethodReference() {
        myFixture.configureByText(
            "x.kt", """
                
        class A { 
            fun foo(a: String) {
                var b = a
            } 
        }
        
        
        class B{
            fun bar(){
                var c = A().foo.<caret>("1")
            }
        }
      """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        assertNotNull(elements.firstOrNull() { element -> element.lookupString.contains("Safe delete", ignoreCase = true) })
    }

    @Test
    fun testVariable() {
        myFixture.configureByText(
            "x.kt", """
                
        class A { 
            fun foo(a.<caret>: String) {
                var b = a
            } 
        }
        
        
        class B{
            fun bar(){
                var c = A().foo("1")
            }
        }
      """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        assertNotNull(elements.firstOrNull { element -> element.lookupString.contains("Safe delete", ignoreCase = true) })
    }
    @Test
    fun testVariableReference() {
        myFixture.configureByText(
            "x.kt", """
                
        class A { 
            fun foo(a: String) {
                var b = a.<caret>
            } 
        }
        
        
        class B{
            fun bar(){
                var c = A().foo("1")
            }
        }
      """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        assertNotNull(elements.firstOrNull { element -> element.lookupString.contains("Safe delete", ignoreCase = true) })
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}