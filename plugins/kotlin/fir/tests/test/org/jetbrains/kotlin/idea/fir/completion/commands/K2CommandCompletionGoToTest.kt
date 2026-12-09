// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.completion.commands

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.util.registry.Registry
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
@RegistryKey(key = "ide.completion.command.enabled", value = "false")
@RegistryKey(key = "ide.completion.command.force.enabled", value = "true")
class K2CommandCompletionGoToTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testGoToSuperMethod(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            open class TestSuper {
                open fun foo() {}
            
                class Child : TestSuper() {
                    override fun foo.<caret>() {
                        super.foo()
                        println()
                    }
                }
            }""".trimIndent()
        )
        withContext(Dispatchers.EDT) {
            val elements = myFixture.completeBasic()
            selectItem(myFixture, elements.first { element -> element.lookupString.contains("Go to super", ignoreCase = true) })
        }
        myFixture.checkResult(
            """
            open class TestSuper {
                open fun foo<caret>() {}
            
                class Child : TestSuper() {
                    override fun foo() {
                        super.foo()
                        println()
                    }
                }
            }""".trimIndent()
        )
    }

    @Test
    fun testGoToDeclaration(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
            fun main() {
                val a = "1"
                print(a.<caret>)
            }
            """.trimIndent()
        )
        withContext(Dispatchers.EDT) {
            val elements = myFixture.completeBasic()
            selectItem(myFixture, elements.first { element -> element.lookupString.contains("Go to decl", ignoreCase = true) })
        }
        myFixture.checkResult(
            """
            fun main() {
                val a<caret> = "1"
                print(a)
            }
            """.trimIndent()
        )
    }

    @Test
    fun testCommandsOnlyGoToImplementation(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        Registry.get("ide.completion.command.force.enabled").setValue(true, myFixture.testRootDisposable)
        myFixture.configureByText(
            "x.kt", """
        interface A{
        
            fun a..<caret>()
        
            class B : A{
        
                override fun a() {
        
                }
            }
        }
      """.trimIndent()
        )
        withContext(Dispatchers.EDT) {
            val elements = myFixture.completeBasic()
            selectItem(myFixture, elements.first { element -> element.lookupString.contains("Go to impl", ignoreCase = true) })
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
        }
        myFixture.checkResult(
            """
        interface A{
        
            fun a()
        
            class B : A{
        
                override fun a<caret>() {
        
                }
            }
        }
      """.trimIndent()
        )
    }

    @Test
    fun testGoToImplementationNotOfferedForSamInterface() {
        myFixture.configureByText(
            "x.kt", """
            fun interface Predicate {
                fun accept.<caret>(): Boolean
            }

            fun usage() {
                val p = Predicate { true }
            }
            """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        // A SAM interface that is only instantiated via lambdas has no class inheritors, and Kotlin's
        // Go To Implementation does not navigate to such instantiations, so the command must not be offered.
        assertTrue(
            elements == null || elements.none { it.lookupString.contains("Go to impl", ignoreCase = true) },
            "'Go to implementation' must not be offered for a SAM interface with no explicit inheritors"
        )
    }

    @Test
    fun testGoToImplementationOfferedForSamInterfaceWithExplicitImplementation() {
        myFixture.configureByText(
            "x.kt", """
            fun interface Predicate {
                fun accept.<caret>(): Boolean
            }

            class AlwaysTrue : Predicate {
                override fun accept(): Boolean = true
            }
            """.trimIndent()
        )
        val elements = myFixture.completeBasic()
        assertTrue(
            elements != null && elements.any { it.lookupString.contains("Go to impl", ignoreCase = true) },
            "'Go to implementation' must be offered for a SAM interface that has an explicit inheritor"
        )
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
