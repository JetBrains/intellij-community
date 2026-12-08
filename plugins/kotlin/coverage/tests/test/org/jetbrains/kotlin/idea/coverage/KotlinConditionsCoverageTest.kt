// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.coverage

import com.intellij.coverage.coverageIntegrationFixture
import com.intellij.coverage.coverageProjectFixture
import com.intellij.coverage.view.CONDITIONS_PROJECT_DIR
import com.intellij.coverage.view.assertHints
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Test

@TestApplication
class KotlinConditionsCoverageTest {
    companion object {
        private val projectFixture = coverageProjectFixture(CONDITIONS_PROJECT_DIR)
    }

    private val coverage by coverageIntegrationFixture(projectFixture)

    @Test
    fun `test kotlin switches hints`(): Unit = coverage.assertHints("KtSwitches", true)

    @Test
    fun `test kotlin conditions hints`(): Unit = coverage.assertHints("KtConditions", true)

    @Test
    fun `test kotlin comments and parentheses`(): Unit = coverage.assertHints("KtCommentsAndParentheses", true)

    @Test
    fun `test kotlin all conditions`(): Unit = coverage.assertHints("KtAllConditions", true)

    @Test
    fun `test kotlin nullability`(): Unit = coverage.assertHints("KtNullability", true)

    @Test
    fun `test kotlin line breaks`(): Unit = coverage.assertHints("KtLineBreaks", true)

    @Test
    fun `test kotlin jacoco switches hints`(): Unit = coverage.assertHints("KtSwitches", false)

    @Test
    fun `test kotlin jacoco conditions hints`(): Unit = coverage.assertHints("KtConditions", false)

    @Test
    fun `test kotlin jacoco comments and parentheses`(): Unit = coverage.assertHints("KtCommentsAndParentheses", false)

    @Test
    fun `test kotlin jacoco all conditions`(): Unit = coverage.assertHints("KtAllConditions", false)

    @Test
    fun `test kotlin jacoco nullability`(): Unit = coverage.assertHints("KtNullability", false)

    @Test
    fun `test kotlin jacoco line breaks`(): Unit = coverage.assertHints("KtLineBreaks", false)

    @Test
    fun `test kotlin special constructs`(): Unit = coverage.assertHints("KtSpecialConstructs", true)

    @Test
    fun `test kotlin jacoco special constructs`(): Unit = coverage.assertHints("KtSpecialConstructs", false)
}
