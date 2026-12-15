// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.refactoring.inline

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.psi.PsiElement
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.containers.MultiMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class KotlinInlineReturnConflictsTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    @Test
    fun multipleReturns() {
        assertConflicts(
            "fun f(n: Int): Int { if (n < 0) return 0; return n }",
            "Cannot perform refactoring.\nInline Function is not supported for functions with multiple return statements."
        )
    }

    @Test
    fun returnBeforeLastStatement() {
        assertConflicts(
            "fun f(n: Int): Int { while (true) { if (n < 0) return@f 0 } }",
            "Cannot perform refactoring.\n" +
                    "Inline Function is not supported for functions with return statements not at the end of the body."
        )
    }

    @Test
    fun returnAtEnd() {
        assertConflicts("fun f(n: Int): Int { return n }")
    }

    @Test
    fun returnInLocalFunction() {
        assertConflicts("fun f(n: Int): Int { fun local(): Int { if (n < 0) return 0; return n }; return local() }")
    }

    @Test
    fun returnInLambda() {
        assertConflicts("fun f(n: Int): Int { val local = local@{ if (n < 0) return@local 0; n }; return local() }")
    }

    @Test
    fun unusedFunctionWithMultipleReturns() {
        assertConflicts("fun f(n: Int): Int { if (n < 0) return 0; return n }", withUsage = false)
    }

    private fun assertConflicts(code: String, vararg expected: String, withUsage: Boolean = true) = timeoutRunBlocking {
        withContext(Dispatchers.EDT) {
            fixture.configureByText("test.kt", if (withUsage) "$code\nfun usage() { f(1) }" else code)
        }
        val messages = readAction {
            val function = (fixture.file as KtFile).declarations.first() as KtNamedFunction
            val processor = KotlinInlineFunctionProcessor(
                declaration = function,
                reference = null,
                inlineThisOnly = false,
                deleteAfter = true,
                project = fixture.project
            )
            val conflicts = MultiMap<PsiElement, String>()
            processor.collectConflicts(processor.findUsages(), conflicts)
            conflicts.values().toList()
        }
        assertEquals(expected.toList(), messages)
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
