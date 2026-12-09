// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.completion.commands

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
@RegistryKey(key = "ide.completion.command.enabled", value = "false")
@RegistryKey(key = "ide.completion.command.force.enabled", value = "true")
class K2CommandCompletionSurroundWithTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testNoExceptionForPackages() {
        myFixture.configureByText(
            "x.kt", """
        package a.b.c.<caret>
        class A { 
            fun foo(a: String) {
                println(a)
            } 
        }
      """.trimIndent()
        )
        myFixture.completeBasic()
    }

    @Test
    fun testSurroundWithIf(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        myFixture.configureByText(
            "x.kt", """
        class A { 
            fun foo(a: String) {
                println(a).<caret>
            } 
        }
      """.trimIndent()
        )
        withContext(Dispatchers.EDT) {
            val elements = myFixture.completeBasic()
            selectItem(myFixture, elements.first { element -> element.lookupString.contains("Surround with 'If'", ignoreCase = true) })
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
        }
        myFixture.checkResult(
            """
            class A { 
                fun foo(a: String) {
                    if () {
                        println(a)
                    }
                } 
            }""".trimIndent()
        )
    }

    @Test
    fun testNoSurround() {
        myFixture.configureByText(
            "x.kt", """
        class A { 
            fun foo(a: String) {
                println(a.<caret>)
            } 
        }
      """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        assertNull(elements.firstOrNull { element -> element.lookupString.contains("Surround with 'If'", ignoreCase = true) } )
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}