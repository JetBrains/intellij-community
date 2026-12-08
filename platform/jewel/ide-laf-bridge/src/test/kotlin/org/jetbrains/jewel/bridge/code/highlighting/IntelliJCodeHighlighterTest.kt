// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.bridge.code.highlighting

import androidx.compose.ui.graphics.Color
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.jetbrains.plugins.textmate.TextMateService
import org.jetbrains.plugins.textmate.TextMateServiceImpl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@Suppress("RAW_RUN_BLOCKING")
@TestApplication
internal class IntelliJCodeHighlighterTest {
    companion object {
        private val projectFixture = projectFixture()

        @Suppress("unused") private val moduleFixture = projectFixture.moduleFixture()
    }

    private lateinit var highlighter: IntelliJCodeHighlighter

    @BeforeEach
    fun setUp() {
        val textMateService = TextMateService.getInstance() as TextMateServiceImpl

        // Calling this to ensure initialization happens
        textMateService.customHighlightingColors
        timeoutRunBlocking { withContext(Dispatchers.EDT) { UIUtil.dispatchAllInvocationEvents() } }

        highlighter = IntelliJCodeHighlighter(projectFixture.get(), flowOf(Unit))
    }

    @Test
    fun `should highlight html code using native highlighter`() {
        val code = "<p>Hello, Text!</p>"
        val languageName = "HTML"

        val annotatedString = runBlocking { highlighter.highlight(code, languageName).last() }

        assertTrue(annotatedString.spanStyles.isNotEmpty(), "HTML code should have been highlighted")
        assertFalse(
            annotatedString.spanStyles.all { it.item.color == Color.Unspecified },
            "At least one token should have a color",
        )
    }

    @Test
    fun `should highlight unsupported language using TextMate fallback`() {
        val code =
            $$"""
            |<?php
            |function greet() {
            |    $world = "Hello World";
            |    return $world;
            |}
            |
            |echo greet();
            |?>
            """
                .trimMargin()
        val languageName = "php" // Assuming the PHP plugin isn't installed, so it can fall back to TextMate

        val annotatedString = runBlocking { highlighter.highlight(code, languageName).last() }

        assertTrue(annotatedString.spanStyles.size > 1, "PHP code should be highlighted by TextMate")
    }

    @Test
    fun `should return plain text for unknown language`() {
        val code = "some random text"
        val languageName = "not-a-real-language"

        val annotatedString = runBlocking { highlighter.highlight(code, languageName).last() }

        assertTrue(annotatedString.spanStyles.isEmpty(), "Unknown language should not be highlighted")
    }

    @Test
    fun `should return plain text for blank language name`() {
        val code = "public class Test {}"

        val annotatedString = runBlocking { highlighter.highlight(code, "").last() }

        assertEquals(code, annotatedString.text)
        assertTrue(annotatedString.spanStyles.isEmpty())
    }
}
