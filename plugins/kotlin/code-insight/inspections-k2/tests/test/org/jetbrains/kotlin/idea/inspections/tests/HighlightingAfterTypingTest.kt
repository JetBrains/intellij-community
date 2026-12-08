// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.inspections.tests

import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.artifacts.KotlinJvmLightProjectDescriptor
import org.jetbrains.kotlin.idea.codeInsight.inspections.UnusedSymbolInspection
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class HighlightingAfterTypingTest {
    private val fixture by lightJavaCodeInsightFixture(projectFixture)

    @Test
    fun testTypingInsideCodeBlockDoesNotLeadToIncorrectlyUnusedSymbols() {
        val documentText = """
             fun <warning descr="Function \"lazy3\" is never used">lazy3</warning>(initializer: () -> Unit) {
                initializer.invoke()<caret>
             }
        """.trimIndent()
        fixture.enableInspections(UnusedSymbolInspection())
        fixture.configureByText(KotlinFileType.INSTANCE, documentText)
        fixture.checkHighlighting(true, false, false, false)

        runInEdtAndWait { fixture.type("\n") }
        assertEquals(1, fixture.doHighlighting(HighlightSeverity.WARNING).size)
    }

    companion object {
        private val projectFixture = lightJavaProjectFixture(KotlinJvmLightProjectDescriptor.DEFAULT)
    }
}
