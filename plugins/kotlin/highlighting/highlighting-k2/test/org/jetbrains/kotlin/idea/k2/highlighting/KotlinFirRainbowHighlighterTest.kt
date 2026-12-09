// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.highlighting

import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class KotlinFirRainbowHighlighterTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    @Test
    fun testRainbowSimple() {
        checkRainbow(
            """
             fun main(<rainbow color='ff000003'>args</rainbow>: Array<String>) {
                  val <rainbow color='ff000004'>local1</rainbow> = ""
                  println(<rainbow color='ff000004'>local1</rainbow> + <rainbow color='ff000003'>args</rainbow>)
             }
        """
        )
    }

    @Test
    fun testRainbowNestedIt() {
        checkRainbow(
            """
             fun main(<rainbow color='ff000003'>args</rainbow>: Array<String>) {
                  listOf("abc", "def").filter { <rainbow color='ff000002'>it</rainbow>.any { <rainbow color='ff000003'>it</rainbow> == 'a' } }
             }
        """
        )
    }

    @Test
    fun testRainbowNestedVal() {
        checkRainbow(
            """
             fun some() {
                 run {
                     val <rainbow color='ff000001'>name</rainbow> = 1
                     <rainbow color='ff000001'>name</rainbow>
                     run {
                         val <rainbow color='ff000004'>name</rainbow> = 2
                         <rainbow color='ff000004'>name</rainbow>
                     }
                 }
             }
            """
        )
    }

    @Test
    fun testAssignmentIt() {
        checkRainbow(
            """
            val f : (Int) -> Unit = {
                val <rainbow color='ff000004'>t</rainbow> = <rainbow color='ff000002'>it</rainbow>
                <rainbow color='ff000002'>it</rainbow>
            }
        """
        )
    }

    @Test
    fun testRainbowNestedAnonymousFunction() {
        checkRainbow(
            """
            fun main() {
                listOf("abc", "def").filter(fun(<rainbow color='ff000002'>it</rainbow>): Boolean {
                    return <rainbow color='ff000002'>it</rainbow>.any(fun(<rainbow color='ff000003'>it</rainbow>): Boolean {
                        return <rainbow color='ff000003'>it</rainbow> == 'a'
                    })
                })
            }
        """
        )
    }

    @Test
    fun testKDoc() {
        checkRainbow(
            """
             /**
              * @param <rainbow color='ff000003'>args</rainbow> foo
              */
             fun main(<rainbow color='ff000003'>args</rainbow>: Array<String>) {
             }
        """
        )
    }

    @Test
    fun testQualified() {
        checkRainbow(
            """
             data class Foo(val bar: String)

             fun main(<rainbow color='ff000004'>foo</rainbow>: Foo) {
                  println(<rainbow color='ff000004'>foo</rainbow>.bar)
                  System.out.println(<rainbow color='ff000004'>foo</rainbow>)
             }
        """
        )
    }

    @Test
    fun testDestructuring() {
        checkRainbow(
            """
            fun foo() {
                val (<rainbow color='ff000003'>a</rainbow>, <rainbow color='ff000004'>b</rainbow>) = 1 to 2

                println(<rainbow color='ff000003'>a</rainbow>)
                println(<rainbow color='ff000004'>b</rainbow>)
            }
        """
        )
    }

    @Test
    fun testInitBlock() {
        checkRainbow(
            """
            class Some {
                init {
                    val <rainbow color='ff000004'>x</rainbow> = 128
                    println(<rainbow color='ff000004'>x</rainbow>)

                    run {
                        println(<rainbow color='ff000004'>x</rainbow>)
                    }
                    fun some() {
                        val <rainbow color='ff000003'>b</rainbow> = 299
                        println(<rainbow color='ff000003'>b</rainbow> + <rainbow color='ff000004'>x</rainbow>)
                    }
                }
            }"""
        )
    }

    private fun checkRainbow(code: String): Unit = timeoutRunBlocking(1.minutes) {
        withContext(Dispatchers.EDT) {
            myFixture.testRainbow("rainbow.kt", code, true, true)
        }
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
