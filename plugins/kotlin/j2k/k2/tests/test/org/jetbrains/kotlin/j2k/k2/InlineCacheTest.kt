// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.j2k.k2

import com.intellij.openapi.application.readActionBlocking
import com.intellij.openapi.project.Project
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiDeclarationStatement
import com.intellij.psi.PsiElementFactory
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiTypes
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.jetbrains.kotlin.idea.refactoring.inline.codeInliner.UsageReplacementStrategy
import org.jetbrains.kotlin.j2k.inline.J2KInlineCache.Companion.findUsageReplacementStrategy
import org.jetbrains.kotlin.j2k.inline.J2KInlineCache.Companion.setUsageReplacementStrategy
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtReferenceExpression
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class InlineCacheTest {
    private val project: Project get() = projectFixture.get()

    @Test
    fun `test valid value`(): Unit = timeoutRunBlocking {
        readActionBlocking {
            val method = createJavaMethod()
            method.setUsageReplacementStrategy(strategy)
            assertNotNull(method.findUsageReplacementStrategy(withValidation = true))
            assertNotNull(method.findUsageReplacementStrategy(withValidation = false))
        }
    }

    @Test
    fun `test valid value after change`(): Unit = timeoutRunBlocking {
        readActionBlocking {
            val method = createJavaMethod()
            method.setUsageReplacementStrategy(strategy)
            val originalText = method.text
            val body = method.body
            val javaExpression = createJavaDeclaration()
            val newElement = body?.addAfter(javaExpression, body.statements.first())
            assertTrue(originalText != method.text)
            newElement?.delete()
            assertTrue(originalText == method.text)

            assertNotNull(method.findUsageReplacementStrategy(withValidation = true))
            assertNotNull(method.findUsageReplacementStrategy(withValidation = false))
        }
    }

    @Test
    fun `test invalid value`(): Unit = timeoutRunBlocking {
        readActionBlocking {
            val method = createJavaMethod()
            method.setUsageReplacementStrategy(strategy)
            val originalText = method.text
            method.body?.statements?.firstOrNull()?.delete()

            assertTrue(originalText != method.text)
            assertNull(method.findUsageReplacementStrategy(withValidation = true))
            assertNotNull(method.findUsageReplacementStrategy(withValidation = false))
        }
    }

    private fun createJavaMethod(): PsiMethod = javaFactory.createMethodFromText(
        """void dummyFunction() {
                |    int a = 4;
                |}
            """.trimMargin(),
        null,
    )

    private fun createJavaDeclaration(): PsiDeclarationStatement = javaFactory.createVariableDeclarationStatement(
      "number",
      PsiTypes.intType(),
      javaFactory.createExpressionFromText("1 + 3", null),
    )

    private val javaFactory: PsiElementFactory get() = JavaPsiFacade.getElementFactory(project)

    private val strategy = object : UsageReplacementStrategy {
        override fun createReplacer(usage: KtReferenceExpression): () -> KtElement? = TODO()
    }

    companion object {
        private val projectFixture = projectFixture()
    }
}
