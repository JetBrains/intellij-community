// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.completion.commands

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.completion.command.CommandCompletionLookupElement
import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementCustomPreviewHolder
import com.intellij.codeInsight.lookup.LookupEvent
import com.intellij.codeInsight.lookup.impl.LookupImpl
import com.intellij.codeInsight.template.impl.LiveTemplateCompletionContributor
import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.modcommand.ActionContext
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.registry.Registry
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.awaitPendingNavigation
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
@RegistryKey(key = "ide.completion.command.enabled", value = "false")
class K2CommandCompletionTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testRedCompletion(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            fun main() {
              val a: String = 1.<caret>
            }
        """.trimIndent()
        )
        withContext(Dispatchers.EDT) {
            val elements = myFixture.completeBasic()
            selectItem(myFixture, elements.first { element -> element.lookupString.contains("Change type of", ignoreCase = true) })
        }
        myFixture.checkResult(
            """
            fun main() {
              val a: Int = 1
            }
        """.trimIndent()
        )
    }

    @Test
    fun testChangeSignature() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
        class A { 
            fun foo() <caret>{
            } 
        }
      """.trimIndent()
        )
        myFixture.doHighlighting()
        myFixture.type(".")
        val elements = myFixture.completeBasic()
        assertNotNull(elements.firstOrNull() { element -> element.lookupString.contains("Change Sign", ignoreCase = true) })
    }

    @Test
    fun testRenameParameter() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt",
            """
            class A { 
                fun foo(a<caret>: String){
                } 
            }
            """.trimIndent()
        )
        myFixture.doHighlighting()
        myFixture.type(".")
        val elements = myFixture.completeBasic()
        val element = elements
            .firstOrNull { element -> element.lookupString.contains("Rename", ignoreCase = true) }
            ?.`as`(CommandCompletionLookupElement::class.java)
        assertNotNull(element)
        assertEquals(TextRange(23, 24), element?.highlighting?.range)
    }

    @Test
    fun testRenameMethod() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
        class A { 
            fun foo() <caret>{
            } 
        }
      """.trimIndent()
        )
        myFixture.doHighlighting()
        myFixture.type(".")
        val elements = myFixture.completeBasic()
        val lookupElement = elements
            .firstOrNull { element -> element.lookupString.contains("rename", ignoreCase = true) }
            ?.`as`(CommandCompletionLookupElement::class.java)
        assertNotNull(lookupElement)
        assertEquals(TextRange(19, 22), (lookupElement as CommandCompletionLookupElement).highlighting?.range)
    }

    @Test
    fun testRenameMethod2() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
        class A { 
            fun foo() {
            }<caret> 
        }
      """.trimIndent()
        )
        myFixture.doHighlighting()
        myFixture.type(".")
        val elements = myFixture.completeBasic()
        val lookupElement = elements
            .firstOrNull { element -> element.lookupString.contains("rename", ignoreCase = true) }
            ?.`as`(CommandCompletionLookupElement::class.java)
        assertNotNull(lookupElement)
        assertEquals(TextRange(19, 22), (lookupElement as CommandCompletionLookupElement).highlighting?.range)
    }

    @Test
    fun testRenameMethod3() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
        class A { 
            fun foo<caret>() {
            }
        }
      """.trimIndent()
        )
        myFixture.doHighlighting()
        myFixture.type(".")
        val elements = myFixture.completeBasic()
        val lookupElement = elements
            .firstOrNull { element -> element.lookupString.contains("rename", ignoreCase = true) }
            ?.`as`(CommandCompletionLookupElement::class.java)
        assertNotNull(lookupElement)
        assertEquals(TextRange(19, 22), (lookupElement as CommandCompletionLookupElement).highlighting?.range)
    }

    @Test
    fun testRenameMethod4() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
        class A { 
            fun foo<caret>(): String  = "1"
        }
      """.trimIndent()
        )
        myFixture.doHighlighting()
        myFixture.type(".")
        val elements = myFixture.completeBasic()
        val lookupElement = elements
            .firstOrNull { element -> element.lookupString.contains("rename", ignoreCase = true) }
            ?.`as`(CommandCompletionLookupElement::class.java)
        assertNotNull(lookupElement)
        assertEquals(TextRange(19, 22), (lookupElement as CommandCompletionLookupElement).highlighting?.range)
    }

    @Test
    fun testRenameMethod5() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
        class A { 
            fun foo() <caret>: String  = "1"
        }
      """.trimIndent()
        )
        myFixture.doHighlighting()
        myFixture.type(".")
        val elements = myFixture.completeBasic()
        val lookupElement = elements
            .firstOrNull { element -> element.lookupString.contains("rename", ignoreCase = true) }
            ?.`as`(CommandCompletionLookupElement::class.java)
        assertNotNull(lookupElement)
        assertEquals(TextRange(19, 22), (lookupElement as CommandCompletionLookupElement).highlighting?.range)
    }

    @Test
    fun testRenameClass() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
        class A<caret> { 
            fun foo() {
            } 
        }
      """.trimIndent()
        )
        myFixture.doHighlighting()
        myFixture.type(".")
        val elements = myFixture.completeBasic()
        assertNotNull(elements.firstOrNull() { element -> element.lookupString.contains("rename", ignoreCase = true) })
    }


    @Test
    fun testFormat(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            fun main() {
              val a:                                                    String = "1"
            }.<caret>
        """.trimIndent()
        )
        withContext(Dispatchers.EDT) {
            val elements = myFixture.completeBasic()
            selectItem(myFixture, elements.first { element -> element.lookupString.equals("Reformat code", ignoreCase = true) })
        }
        myFixture.checkResult(
            """
            fun main() {
                val a: String = "1"
            }
        """.trimIndent()
        )
    }

    @Test
    fun testCommentPsiElementByLine(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            fun main() {
              val a: String = "1"
            }.<caret>
        """.trimIndent()
        )
        withContext(Dispatchers.EDT) {
            val elements = myFixture.completeBasic()
            selectItem(myFixture, elements.first { element -> element.lookupString.contains("Comment with line", ignoreCase = true) })
        }
        myFixture.checkResult(
            """
            //fun main() {
            //  val a: String = "1"
            //}
        """.trimIndent()
        )
    }

    @Test
    fun testCommentPsiElementByBlock(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            fun main() {
              val a: String = "1"
            }.<caret>
        """.trimIndent()
        )
        withContext(Dispatchers.EDT) {
            val elements = myFixture.completeBasic()
            selectItem(myFixture, elements.first { element -> element.lookupString.contains("Comment with block", ignoreCase = true) })
        }
        myFixture.checkResult(
            """
            /*
            fun main() {
              val a: String = "1"
            }*/
            
        """.trimIndent()
        )
    }

    @Test
    fun testDeletePsiElement(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            fun main() {
              val a: String = "1"
            }.<caret>
        """.trimIndent()
        )
        withContext(Dispatchers.EDT) {
            val elements = myFixture.completeBasic()
            selectItem(myFixture, elements.first { element -> element.lookupString.contains("Delete", ignoreCase = true) })
        }
        myFixture.checkResult(
            ""
        )
    }

    @Test
    fun testGenerate(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            class A{
                .<caret>    
            }
            """.trimIndent()
        )
        withContext(Dispatchers.EDT) {
            val elements = myFixture.completeBasic()
            selectItem(myFixture, elements.first { element -> element.lookupString.contains("Generate 'Secondary", ignoreCase = true) })
        }
        myFixture.checkResult(
            """
            class A{
                constructor()
            }
            """.trimIndent()
        )
    }

    @Test
    fun testEmptyFile() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            val<caret>
            """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        assertTrue(elements.isNotEmpty())
    }

    @Test
    fun testCopyFqn(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            class A.<caret>{
            
            }
            """.trimIndent()
        )
        withContext(Dispatchers.EDT) {
            val elements = myFixture.completeBasic()
            selectItem(myFixture, elements.first { element -> element.lookupString.contains("Copy ref", ignoreCase = true) })
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
            myFixture.performEditorAction(IdeActions.ACTION_EDITOR_PASTE)
        }
        myFixture.checkResult(
            """
            class AA{
            
            }
            """.trimIndent()
        )
    }

    @Test
    fun testCommandsOnlyGoToImplementationNotFound() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
        interface A{
            fun a..<caret>()
        }
      """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        assertFalse(elements.any { element -> element.lookupString.contains("Go to impl", ignoreCase = true) })
    }

    @Test
    fun testIntroduceParameter(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            fun foo() {
            
                val a = "1".<caret>
            }""".trimIndent()
        )
        withContext(Dispatchers.EDT) {
            val elements = myFixture.completeBasic()
            selectItem(myFixture, elements.first { element -> element.lookupString.contains("Introduce parameter", ignoreCase = true) })
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
            myFixture.performEditorAction(IdeActions.ACTION_EDITOR_ENTER)
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
        }
        myFixture.checkResult(
            """
            fun foo(string: String) {

                val a = string
                
            }""".trimIndent()
        )
    }

    @Test
    fun testExtractMethodInChainCall() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            class A {
                fun f() : String = ""
                
                fun f() {
                    A().f().<caret>
                }
            }
        """.trimIndent())

        val elements = myFixture.completeBasic()
        assertTrue(elements.any { element -> element.lookupString.contains("Extract function", ignoreCase = true) })
    }

    @Test
    fun testExtractMethodInChainCallWithPrefix() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            class A {
                fun f() : String = ""
                
                fun f() {
                    A().<caret>.f()
                }
            """
        )

        val elements = myFixture.completeBasic()
        assertTrue(elements.any { element -> element.lookupString.contains("Extract function", ignoreCase = true) })
    }

    @Test
    fun testExtractMethodInControlFlowForAfterLBrace() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            fun foo() {
                for (i in 1..10) {.<caret>
                    println(i)
                }
            }
        """.trimIndent())
        val elements = myFixture.completeBasic()
        assertTrue(elements.any { element -> element.lookupString.contains("Extract function", ignoreCase = true) })
    }

    @Test
    fun testExtractMethodInControlFlowForAfterRBrace() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            fun foo() {
                for (i in 1..10) {
                }.<caret>
            }
            """
        )
        val elements = myFixture.completeBasic()
        assertTrue(elements.any { element -> element.lookupString.contains("Extract function", ignoreCase = true) })
    }

    @Test
    fun testExtractMethodInControlFlowIf() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            fun foo() {
                if(true) {.<caret>
                }
            }
            """
        )
        val elements = myFixture.completeBasic()
        assertTrue(elements.any { element -> element.lookupString.contains("Extract function", ignoreCase = true) })
    }

    @Test
    fun testExtractMethodInControlFlowIfElse() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            fun foo() {
                if(true) {
                } else {.<caret>
                }
            }
            """
        )
        val elements = myFixture.completeBasic()
        assertTrue(elements.any { element -> element.lookupString.contains("Extract function", ignoreCase = true) })
    }

    @Test
    fun testExtractMethodInControlFlowIfElseIf() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            fun foo() {
                if(true) {
                } else if (true) {
                } else if (true) {.<caret>
                } else {
                }
            }
            """
        )
    }

    @Test
    fun testInlineMethod(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            fun foo() {
            
                val a = "1"
            }
            
            fun bar(){
                foo().<caret>
            }
            """.trimIndent()
        )
        withContext(Dispatchers.EDT) {
            val elements = myFixture.completeBasic()
            selectItem(myFixture, elements.first { element -> element.lookupString.contains("Inline", ignoreCase = true) })
        }
        myFixture.checkResult(
            """
            fun bar() {
                val a = "1"
            }""".trimIndent()
        )
    }

    @Test
    fun testInlineMethodOnIdentifier(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            fun foo.<caret>() {
            
                val a = "1"
            }
            
            fun bar(){
                foo()
            }
            """.trimIndent()
        )
        withContext(Dispatchers.EDT) {
            val elements = myFixture.completeBasic()
            selectItem(myFixture, elements.first { element -> element.lookupString.contains("Inline", ignoreCase = true) })
        }
        myFixture.checkResult(
            """
            fun bar() {
                val a = "1"
            }""".trimIndent()
        )
    }

    @Test
    fun testInlineMethodOnRBracket(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            fun foo() {
            
                val a = "1"
            }.<caret>
            
            fun bar(){
                foo()
            }
            """.trimIndent()
        )
        withContext(Dispatchers.EDT) {
            val elements = myFixture.completeBasic()
            selectItem(myFixture, elements.first { element -> element.lookupString.contains("Inline", ignoreCase = true) })
        }
        myFixture.checkResult(
            """
            fun bar() {
                val a = "1"
            }""".trimIndent()
        )
    }

    @Test
    fun testInlineProperty(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            fun bar() {
                val a = "1"
                println(a.<caret>)
            }
            """.trimIndent()
        )
        withContext(Dispatchers.EDT) {
            val elements = myFixture.completeBasic()
            selectItem(myFixture, elements.first { element -> element.lookupString.contains("Inline Property", ignoreCase = true) })
        }
        myFixture.checkResult(
            """
            fun bar() {
                println("1")
            }
            """.trimIndent()
        )
    }

    @Test
    fun testInlinePropertyOnDeclaration(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            fun bar() {
                val a.<caret> = "1"
                println(a)
            }
            """.trimIndent()
        )
        withContext(Dispatchers.EDT) {
            val elements = myFixture.completeBasic()
            selectItem(myFixture, elements.first { element -> element.lookupString.contains("Inline Property", ignoreCase = true) })
        }
        myFixture.checkResult(
            """
            fun bar() {
                println("1")
            }
            """.trimIndent()
        )
    }

    @Test
    fun testInlinePropertyAbstractAbsent() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            abstract class A {
                abstract val a.<caret>: Int
            }
            """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        assertNull(elements.firstOrNull { element -> element.lookupString.contains("Inline Property", ignoreCase = true) })
    }

    @Test
    fun testInlineMethodAbstractAbsent() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            abstract class A {
                abstract fun foo.<caret>()
            }
            """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        assertNull(elements.firstOrNull { element -> element.lookupString.contains("Inline", ignoreCase = true) })
    }

    @Test
    fun testInlineMethodExpression(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            fun foo() = 1.<caret>
            
            fun bar(): Int {
                return foo()
            }
            """.trimIndent()
        )
        withContext(Dispatchers.EDT) {
            val elements = myFixture.completeBasic()
            selectItem(myFixture, elements.first { element -> element.lookupString.contains("Inline", ignoreCase = true) })
        }
        myFixture.checkResult(
            """
            fun bar(): Int {
                return 1
            }""".trimIndent()
        )
    }

    @Test
    fun testMoveMethod() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            KotlinFileType.INSTANCE, """
      class Main {
      
          fun a(a2: String): String {
              System.out.println(a2)
              return "1"
          }.<caret>
      
      }
      """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        assertTrue(elements.any { element -> element.lookupString.equals("Move", ignoreCase = true) })
    }

    @Test
    fun testCopyClass() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            KotlinFileType.INSTANCE, """
      public class Main.<caret> {
      }
      """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        assertTrue(elements.any { element -> element.lookupString.equals("Copy", ignoreCase = true) })
    }

    @Test
    fun testCreateFromUsages(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
                fun main() {
                
                    val a = A()
                    a<caret>
                }
                
                class A{}
            """.trimIndent()
        )
        myFixture.type(".aaaa")
        withContext(Dispatchers.EDT) {
            val elements = myFixture.completeBasic()
            TemplateManagerImpl.setTemplateTesting(myFixture.testRootDisposable)
            selectItem(myFixture, elements.first { element -> element.lookupString.contains("Create method", ignoreCase = true) })
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
        }

        myFixture.checkResult(
            """
            fun main() {
            
                val a = A()
                a.aaaa()
            }
            
            class A{
                fun aaaa() {
                    TODO("Not yet implemented")
                }
            }
        """.trimIndent()
        )
    }

    @Test
    fun testNoCreateFromUsagesAfterDoubleDot() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            KotlinFileType.INSTANCE, """
        enum class Color {
          RED, GREEN, BLUE, YELLOW, BROWN
        }

        class A {
          val color = Color.BROWN..<caret>
        }
      """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        assertNull(elements.firstOrNull { element -> element.lookupString.contains("Create method from", ignoreCase = true) })
    }

    @Test
    fun testCreateFromUsagesBeforeSemiComa() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            KotlinFileType.INSTANCE, """
        enum class Color {
          RED, GREEN, BLUE, YELLOW, BROWN
        }

        class A {
          val color = Color.BROWN.<caret>;
        }
      """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        assertTrue(elements.any { element -> element.lookupString.contains("Create method from", ignoreCase = true) })
    }

    @Test
    fun testFirstCompletion() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            fun foo() : String {
                return "1"
            }
            
            fun bar(){
                foo()..<caret>
            }
            """.trimIndent()
        )
        val elements = myFixture.complete(CompletionType.BASIC, 0)
        assertTrue(elements[0].`as`(CommandCompletionLookupElement::class.java) != null)
    }

    @Test
    fun testNoCompletionInsideStringBlock() {
      Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
      myFixture.configureByText(
        "x.kt", """
            class A {
                fun test() {
                    call(
                        ""${'"'}some.a.<caret>
                    ""${'"'}.trimMargin(), "1"
                    )
                }
            }
            
            fun call(key: String, key2: String) {
                println(key + key2)
            }""".trimIndent()
      )
      val elements = myFixture.complete(CompletionType.BASIC, 0)
      assertTrue(elements.none { it.`as`(CommandCompletionLookupElement::class.java) != null })
    }

    @Test
    fun testNoCompletionInsideStringLiteral() {
      Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
      myFixture.configureByText(
        "x.kt", """
            class A {
                fun test3() {
                   call("some.a.<caret>", "1")
                }
            }
            
            fun call(key: String, key2: String) {
                println(key + key2)
            }""".trimIndent()
      )
      val elements = myFixture.complete(CompletionType.BASIC, 0)
      assertTrue(elements.none { it.`as`(CommandCompletionLookupElement::class.java) != null })
    }

    @Test
    fun testNoCompletionInsideStringInsideInterpolation() {
      Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
      myFixture.configureByText(
        "x.kt", """
            class A {
                fun test2(a: String) {
                    call(
                        "some.a.${'$'}{a.<caret>}".trimMargin(), "1"
                    )
                }
            }
            
            fun call(key: String, key2: String) {
                println(key + key2)
            }""".trimIndent()
      )
      val elements = myFixture.complete(CompletionType.BASIC, 0)
      assertFalse(elements.none { it.`as`(CommandCompletionLookupElement::class.java) != null })
    }

    @Test
    fun testNotFirstCompletion() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            fun foo() : Int {
                return 1
            }
            
            fun bar(){
                foo()..<caret>
            }
            """.trimIndent()
        )
        val elements = myFixture.complete(CompletionType.BASIC, 0)
        assertFalse(elements[0].`as`(CommandCompletionLookupElement::class.java) != null)
    }

    @Test
    fun testOptimizeImport() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """"
          import java.util.List.<caret>
          
          class A {
          }""".trimIndent()
        )
        val elements = myFixture.completeBasic()
        assertTrue(elements.any { element -> element.lookupString.contains("Optimize im", ignoreCase = true) })
    }

    @Test
    fun testParameterInfo() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """"
          class A{
            fun call(a: String){}
            
            
            fun test(){
              call(.<caret>)
            }
          }
          """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        assertTrue(elements.any { element -> element.lookupString.contains("Parameter info", ignoreCase = true) })
    }

    @Test
    fun testShowLiveTemplate() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
          class A {
            fun foo() {
              .<caret>
            }
          }
          """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        assertNotNull(elements.firstOrNull { element -> element.lookupString.contains("Live template", ignoreCase = true) })
    }

    @Test
    fun testIntentionReplaceWithUnderscore() {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
                    fun <K, T> foo(x: (K) -> T): Pair<K, T> = TODO()
                    
                    val x = foo<Int.<caret>, _> { a: Int -> a.toFloat() }
          """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        assertNotNull(elements.firstOrNull { element -> element.lookupString.contains("Replace explicit type with '_'", ignoreCase = true) })
    }

    @Test
    fun testPostfixIterPreview() {
        LiveTemplateCompletionContributor.setShowTemplatesInTests(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            fun test(list: List<String>) {
                list.iter<caret>
            }
        """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        val item = elements.first { element -> element.lookupString.contains("iter", ignoreCase = true) }
            .`as`(LookupElementCustomPreviewHolder::class.java)
        if (item == null) {
            fail<Unit>()
            return
        }
        val preview = runReadAction { item.preview(ActionContext.from(myFixture.editor, myFixture.file)) }
        if (preview !is IntentionPreviewInfo.CustomDiff) {
            fail<Unit>()
            return
        }
        val modifiedText = preview.modifiedText()
        assertTrue(modifiedText.contains("string"), "Expected 'string' variable in preview, got: $modifiedText")
        assertTrue(modifiedText.contains("in list"), "Expected 'in list' in preview, got: $modifiedText")
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}

internal fun selectItem(fixture: JavaCodeInsightTestFixture,
                        item: LookupElement,
                        completionChar: Char = 0.toChar()) {
    val lookup: LookupImpl = fixture.lookup as LookupImpl
    lookup.setCurrentItem(item)
    if (LookupEvent.isSpecialCompletionChar(completionChar)) {
        lookup.finishLookup(completionChar)
    } else {
        fixture.type(completionChar)
    }
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    awaitPendingNavigation(fixture.project)
}
