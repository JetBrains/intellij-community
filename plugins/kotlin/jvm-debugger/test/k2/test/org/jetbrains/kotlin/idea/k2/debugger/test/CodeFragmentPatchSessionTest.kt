// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.debugger.test

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.util.Key
import com.intellij.psi.JavaCodeFragment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiTypes
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.debugger.evaluate.createWorkingCodeFragment
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtBlockCodeFragment
import org.jetbrains.kotlin.psi.KtCodeFragment
import org.jetbrains.kotlin.psi.KtExpressionCodeFragment
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

@TestApplication
class CodeFragmentPatchSessionTest {
    companion object {
        private val projectFixture = kotlinProjectFixture(LightProjectDescriptor.EMPTY_PROJECT_DESCRIPTOR)
    }

    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = LightProjectDescriptor.EMPTY_PROJECT_DESCRIPTOR)
    private val project get() = myFixture.project

    private val copyableKey = Key.create<String>("CodeFragmentPatchSessionTest.copyable")
    private val plainKey = Key.create<String>("CodeFragmentPatchSessionTest.plain")

    @Test
    fun testWorkingFragmentKeepsTheStateOfTheOriginalFragment() {
        val contextElement = contextElement()
        runReadAction {
            val fragment = KtExpressionCodeFragment(project, "fragment.kt", "a - b", "java.util.ArrayList", contextElement)
            val resolveScope = GlobalSearchScope.projectScope(project)
            val exceptionHandler = JavaCodeFragment.ExceptionHandler { true }
            fragment.putCopyableUserData(copyableKey, "copyable")
            fragment.putUserData(plainKey, "plain")
            fragment.forceResolveScope(resolveScope)
            fragment.thisType = PsiTypes.intType()
            fragment.superType = PsiTypes.longType()
            fragment.exceptionHandler = exceptionHandler

            val working = createWorkingCodeFragment(fragment)

            assertFalse(working.isPhysical)
            assertEquals("a - b", working.text)
            assertEquals(fragment.name, working.name)
            assertSame(fragment.context, working.context)
            assertEquals("import java.util.ArrayList", working.importsToString())
            assertEquals("copyable", working.getCopyableUserData(copyableKey))
            assertNull(working.getUserData(plainKey))
            assertSame(resolveScope, working.forcedResolveScope)
            assertEquals(PsiTypes.intType(), working.thisType)
            assertEquals(PsiTypes.longType(), working.superType)
            assertSame(exceptionHandler, working.exceptionHandler)
        }
    }

    @Test
    fun testInPlaceReplaceOffTheEdtNeedsNoWriteAction() {
        val contextElement = contextElement()
        val fragment = runReadAction { KtBlockCodeFragment(project, "fragment.kt", "a - b", null, contextElement) }
        val working = runReadAction { createWorkingCodeFragment(fragment) }

        runReadAction {
            val psiFactory = KtPsiFactory(project)
            working.reference("b").replace(psiFactory.createExpression("(x + y)"))
            working.reference("a").replace(psiFactory.createExpression("(a as Int)"))
        }

        runReadAction {
            assertEquals("(a as Int) - (x + y)", working.text)
            assertEquals("a - b", fragment.text)
        }
    }

    @Test
    fun testInPlaceReplaceOfTheBlockContent() {
        val contextElement = contextElement()
        val fragment = runReadAction { KtBlockCodeFragment(project, "fragment.kt", "a - b", null, contextElement) }
        val working = runReadAction { createWorkingCodeFragment(fragment) as KtBlockCodeFragment }

        runReadAction {
            val wrapped = KtPsiFactory(project).createExpression("run {\n\ta - b\n}")
            working.getContentElement().removeAllChildren()
            working.getContentElement().addChild(wrapped.node)
        }

        runReadAction {
            assertEquals("run {\n\ta - b\n}", working.text)
            assertEquals("a - b", fragment.text)
        }
    }

    private fun contextElement(): PsiElement {
        val file = myFixture.configureByText("context.kt", "fun foo(a: Any, b: Int, x: Int, y: Int) {\n    <caret>a\n}")
        return runReadAction { file.findElementAt(myFixture.caretOffset)!!.parent }
    }

    private fun KtCodeFragment.reference(name: String): KtNameReferenceExpression =
        collectDescendantsOfType<KtNameReferenceExpression> { it.getReferencedName() == name }.single()
}
