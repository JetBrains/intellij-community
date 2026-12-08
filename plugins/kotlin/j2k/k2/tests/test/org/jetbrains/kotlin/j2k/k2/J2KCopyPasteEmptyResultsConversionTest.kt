// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.j2k.k2

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.j2k.copyPaste.ElementAndTextList
import org.jetbrains.kotlin.j2k.copyPaste.convertCodeToKotlin
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

/**
 * Regression test for KTIJ-37629.
 *
 * When the paste target's Kotlin source module can't be resolved, `JavaToKotlinConverter.elementsToKotlin`
 * returns `Result.EMPTY` (no per-element results). The conversion loop must not index past the empty results
 * list; it should fall back to inserting the original Java text unchanged.
 */
@TestApplication
class J2KCopyPasteEmptyResultsConversionTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testConvertWithUnresolvableTargetModuleDoesNotThrow() {
        val javaFile = myFixture.configureByText("C.java", "public class C {}")
        val javaElement = runReadAction { javaFile.firstChild } ?: error("Expected a Java PSI element to convert")

        // A dangling in-memory KtFile has no resolvable source module, so the converter yields Result.EMPTY.
        val target = runReadAction { KtPsiFactory(myFixture.project).createFile("Target.kt", "") }

        val result = timeoutRunBlocking(context = Dispatchers.EDT) {
            ElementAndTextList(listOf<Any>(javaElement)).convertCodeToKotlin(myFixture.project, target)
        }

        // Before the fix: IndexOutOfBoundsException. After: graceful fallback to the original Java text.
        assertFalse(result.isTextChanged, "No conversion expected when the target module is unresolved")
        assertEquals(runReadAction { javaElement.text }, result.text)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
