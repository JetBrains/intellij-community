// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.editor

import com.intellij.openapi.application.EDT
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test
import java.awt.datatransfer.StringSelection
import kotlin.time.Duration.Companion.minutes

@TestApplication
class KDocCopyPastePreProcessorTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testDefaultPaste(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTypeTest(
        """
            Hello
            World
        """.trimIndent(),
        """
            /**
             * <caret>
             */
        """.trimIndent(),
        """
            /**
             * Hello
             * World
             */
        """.trimIndent()
    )
    }

    @Test
    fun testLeadingLineBreak(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTypeTest(
        "\n * second line",
        """
            /**
             * hello
             * first line<caret>
             * second line
             */
        """.trimIndent(),
        """
            /**
             * hello
             * first line
             * second line
             * second line
             */
        """.trimIndent()
    )
    }

    @Test
    fun testPasteRightAfterAsterisks(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTypeTest(
        """
            Hello
            World
        """.trimIndent(),
        """
            /**
             *<caret>
             */
        """.trimIndent(),
        """
            /**
             *Hello
             * World
             */
        """.trimIndent()
    )
    }

    @Test
    fun testPasteNotAlignedText(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTypeTest(
        """
            Hello
                 World
        """.trimIndent(),
        """
            /**
             * <caret>
             */
        """.trimIndent(),
        """
            /**
             * Hello
             *      World
             */
        """.trimIndent()
    )
    }

    @Test
    fun testPasteFirstLineNotAlignedText(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTypeTest(
        """
                  Hello
            World
        """.trimIndent(),
        """
            /**
             * <caret>
             */
        """.trimIndent(),
        """
            /**
             *       Hello
             * World
             */
        """.trimIndent()
    )
    }

    @Test
    fun testPasteTextWithTrailingEmptyLines(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTypeTest(
        """
            Hello
            World
            
            
            
        """.trimIndent(),
        """
            /**
             * <caret>
             */
        """.trimIndent(),
        """
            /**
             * Hello
             * World
             * 
             * 
             * 
             */
        """.trimIndent()
    )
    }

    @Test
    fun testPasteTextWithLeadingEmptyLines(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTypeTest(
        """
            
            
            Hello
            World
        """.trimIndent(),
        """
            /**
             * <caret>
             */
        """.trimIndent(),
        """
            /**
             * 
             * 
             * Hello
             * World
             */
        """.trimIndent()
    )
    }

    @Test
    fun testPasteTextWithLeadingAndTrailingEmptyLines(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTypeTest(
        """
            
            
            Hello
            World
            
            
        """.trimIndent(),
        """
            /**
             * <caret>
             */
        """.trimIndent(),
        """
            /**
             * 
             * 
             * Hello
             * World
             * 
             * 
             */
        """.trimIndent()
    )
    }

    @Test
    fun testPasteTextWithLeadingAndTrailingEmptyLinesAndStar(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTypeTest(
        """
            
            
            * Hello
            * World
            
            
        """.trimIndent(),
        """
            /**
             * <caret>
             */
        """.trimIndent(),
        """
            /**
             * 
            
             * Hello
             * World
            
            
             */
        """.trimIndent()
    )
    }

    @Test
    fun testPasteKotlinCode(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTypeTest(
        """
            fun main(args: Array<String>) {
                println("Hello, world")
            }
        """.trimIndent(),
        """
            /**
             * Example usage:
             * 
             * ```
             * <caret>
             * ```
             */
        """.trimIndent(),
        """
            /**
             * Example usage:
             * 
             * ```
             * fun main(args: Array<String>) {
             *     println("Hello, world")
             * }
             * ```
             */
        """.trimIndent()
    )
    }

    @Test
    fun testPasteComplexMarkdownCode(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTypeTest(
        """
            # Heading
            
            Some long
            text.
            
            1. Item 1
            2. Item 2
            
            ```kotlin
            fun main(args: Array<String>) {
                println("Hello, world")
            }
            ```
            
            > Quote
            
            | id | name |
            |----|------|
            | 1  | John |
            | 2  | Jack |
        """.trimIndent(),
        """
            /**
             * <caret>
             */
        """.trimIndent(),
        """
            /**
             * # Heading
             * 
             * Some long
             * text.
             * 
             * 1. Item 1
             * 2. Item 2
             * 
             * ```kotlin
             * fun main(args: Array<String>) {
             *     println("Hello, world")
             * }
             * ```
             * 
             * > Quote
             * 
             * | id | name |
             * |----|------|
             * | 1  | John |
             * | 2  | Jack |
             */
        """.trimIndent()
    )
    }

    @Test
    fun testNonDocComment(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTypeTest(
        """
            Hello
            World
        """.trimIndent(),
        """
            /* 
             * <caret>
             */
        """.trimIndent(),
        """
            /* 
             * Hello
            World
             */
        """.trimIndent()
    )
    }

    private suspend fun doTypeTest(text: String, beforeText: String, afterText: String) {
        myFixture.configureByText("a.kt", beforeText.trimMargin())
        withContext(Dispatchers.EDT) {
            CopyPasteManager.getInstance().setContents(StringSelection(text))
            EditorTestUtil.performPaste(myFixture.editor)
        }
        myFixture.checkResult(afterText.trimMargin())
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
