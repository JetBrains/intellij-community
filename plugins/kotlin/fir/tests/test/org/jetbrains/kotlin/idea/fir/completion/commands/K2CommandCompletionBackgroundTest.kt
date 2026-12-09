// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.completion.commands

import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo
import com.intellij.codeInsight.lookup.LookupElementCustomPreviewHolder
import com.intellij.modcommand.ActionContext
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.scripting.definitions.runReadAction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
@RegistryKey(key = "ide.completion.command.enabled", value = "false")
@RegistryKey(key = "ide.completion.command.force.enabled", value = "true")
class K2CommandCompletionBackgroundTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testSurroundWithTryCatchPreview() {
        myFixture.configureByText(
            "x.kt", """
        class A { 
            fun foo(a: String) {
                println(a).<caret>
            } 
        }
      """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        val item = elements.first { element -> element.lookupString.contains("Surround with 'Try / catch'", ignoreCase = true) }
        val previewHolder = item.`as`(LookupElementCustomPreviewHolder::class.java)
        runReadAction {
            val preview = previewHolder?.preview(ActionContext.from(myFixture.editor, myFixture.file)) as? IntentionPreviewInfo.CustomDiff
            assertEquals("""
                class A { 
                    fun foo(a: String) {
                        try {
                            println(a)
                        } catch (e: kotlin.Exception) {
                            throw e
                        }
                    } 
                }
            """.trimIndent(), preview?.modifiedText())
        }
    }

    @Test
    fun testOneLinePreview() {
        myFixture.configureByText(
            "A.kt", """
        class A { 
            fun foo() {
                l {
                    println("try").<caret>
                }
            }    
            fun l(s: ()->Unit) {}
        }
      """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        val item = elements.first { element -> element.lookupString.contains("single-line lambda", ignoreCase = true) }
        val previewHolder = item.`as`(LookupElementCustomPreviewHolder::class.java)
        runReadAction {
            val preview = previewHolder?.preview(ActionContext.from(myFixture.editor, myFixture.file)) as? IntentionPreviewInfo.CustomDiff
            assertEquals("""
                class A { 
                    fun foo() {
                        l { println("try") }
                    }    
                    fun l(s: ()->Unit) {}
                }""".trimIndent(), preview?.modifiedText())
        }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}