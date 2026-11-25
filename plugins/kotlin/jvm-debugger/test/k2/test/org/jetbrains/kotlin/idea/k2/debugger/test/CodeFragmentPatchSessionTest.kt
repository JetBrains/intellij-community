// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.debugger.test

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.util.Key
import com.intellij.psi.JavaCodeFragment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiTypes
import com.intellij.psi.search.GlobalSearchScope
import org.jetbrains.kotlin.idea.debugger.evaluate.createWorkingCodeFragment
import org.jetbrains.kotlin.idea.test.KotlinLightPlatformCodeInsightFixtureTestCase
import org.jetbrains.kotlin.psi.KtBlockCodeFragment
import org.jetbrains.kotlin.psi.KtCodeFragment
import org.jetbrains.kotlin.psi.KtExpressionCodeFragment
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

class CodeFragmentPatchSessionTest : KotlinLightPlatformCodeInsightFixtureTestCase() {
    private val copyableKey = Key.create<String>("CodeFragmentPatchSessionTest.copyable")
    private val plainKey = Key.create<String>("CodeFragmentPatchSessionTest.plain")

    fun testWorkingFragmentKeepsTheStateOfTheOriginalFragment() {
        val fragment = KtExpressionCodeFragment(project, "fragment.kt", "a - b", "java.util.ArrayList", contextElement())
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

    fun testInPlaceReplaceOffTheEdtNeedsNoWriteAction() {
        val fragment = KtBlockCodeFragment(project, "fragment.kt", "a - b", null, contextElement())
        val working = createWorkingCodeFragment(fragment)

        onPooledThreadUnderReadAction {
            val psiFactory = KtPsiFactory(project)
            working.reference("b").replace(psiFactory.createExpression("(x + y)"))
            working.reference("a").replace(psiFactory.createExpression("(a as Int)"))
        }

        assertEquals("(a as Int) - (x + y)", working.text)
        assertEquals("a - b", fragment.text)
    }

    fun testInPlaceReplaceOfTheBlockContent() {
        val fragment = KtBlockCodeFragment(project, "fragment.kt", "a - b", null, contextElement())
        val working = createWorkingCodeFragment(fragment) as KtBlockCodeFragment

        onPooledThreadUnderReadAction {
            val wrapped = KtPsiFactory(project).createExpression("run {\n\ta - b\n}")
            working.getContentElement().removeAllChildren()
            working.getContentElement().addChild(wrapped.node)
        }

        assertEquals("run {\n\ta - b\n}", working.text)
        assertEquals("a - b", fragment.text)
    }

    private fun onPooledThreadUnderReadAction(action: () -> Unit) {
        ApplicationManager.getApplication().executeOnPooledThread { runReadAction(action) }.get()
    }

    private fun contextElement(): PsiElement {
        val file = myFixture.configureByText("context.kt", "fun foo(a: Any, b: Int, x: Int, y: Int) {\n    <caret>a\n}")
        return file.findElementAt(myFixture.caretOffset)!!.parent
    }

    private fun KtCodeFragment.reference(name: String): KtNameReferenceExpression =
        collectDescendantsOfType<KtNameReferenceExpression> { it.getReferencedName() == name }.single()
}
