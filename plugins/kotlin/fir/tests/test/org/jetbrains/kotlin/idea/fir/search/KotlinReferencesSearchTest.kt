// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.search

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiReference
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.references.KtDestructuringDeclarationReference
import org.jetbrains.kotlin.idea.references.KtInvokeFunctionReference
import org.jetbrains.kotlin.idea.search.usagesSearch.ExpressionsOfTypeProcessor
import org.jetbrains.kotlin.idea.test.KotlinLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo

@TestApplication
@TestRoot("idea/tests")
@TestMetadata("testData/search/references")
class KotlinReferencesSearchTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    private lateinit var fileName: String

    @BeforeEach
    fun setUpFileName(testInfo: TestInfo) {
        fileName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, false) + ".kt"
    }

    @Test
    fun testPlus() {
        val refs = doTest<KtFunction>()
        assertEquals(3, refs.size)
        assertEquals("+", refs[0].canonicalText)
        assertEquals("plus", refs[1].canonicalText)
        assertEquals("plus", refs[2].canonicalText)
    }

    @Test
    fun testParam() {
        val refs = doTest<KtParameter>()
        assertEquals(3, refs.size)
        assertEquals("n", refs[0].canonicalText)
        assertEquals("component1", refs[1].canonicalText)
        assertTrue(refs[2] is KtDestructuringDeclarationReference)
    }

    @Test
    fun testComponentFun() {
        val refs = doTest<KtFunction>()
        assertEquals(2, refs.size)
        assertEquals("component1", refs[0].canonicalText)
        assertTrue(refs[1] is KtDestructuringDeclarationReference)
    }

    @Test
    fun testInvokeFun() {
        val refs = doTest<KtFunction>()
        assertEquals(2, refs.size)
        assertEquals("invoke", refs[0].canonicalText)
        assertTrue(refs[1] is KtInvokeFunctionReference)
    }

    @Test
    fun testImportAliasSearchInFileWithInvalidDirectory() {
        myFixture.configureByText("Target.kt", "package a\n\nclass Tar<caret>get\n")
        val references = runReadAction {
            val target = myFixture.elementAtCaret.getParentOfType<KtClass>(false)!!
            val invalidDirectory = LightVirtualFile("dir").also { it.isValid = false }
            val usage = object : LightVirtualFile("Usage.kt", KotlinFileType.INSTANCE, "import a.Target as Alias\n\nval x: Alias? = null\n") {
                override fun getParent(): VirtualFile = invalidDirectory
            }
            val usageFile = PsiManager.getInstance(myFixture.project).findFile(usage)!!

            ReferencesSearch.search(target, LocalSearchScope(usageFile)).findAll()
        }
        assertEquals(0, references.size)
    }

    private inline fun <reified T : PsiElement> doTest(): List<PsiReference> {
        val psiFile = myFixture.configureByFile(fileName)
        val func = runReadAction { myFixture.elementAtCaret.getParentOfType<T>(false)!! }
        val refs = runReadActionBlocking { ReferencesSearch.search(func).findAll().sortedBy { it.element.textRange.startOffset } }

        // check that local reference search gives the same result
        try {
            ExpressionsOfTypeProcessor.prodMode()
            val localRefs = runReadActionBlocking { ReferencesSearch.search(func, LocalSearchScope(psiFile)).findAll() }
            assertEquals(refs.size, localRefs.size)
        } finally {
            ExpressionsOfTypeProcessor.resetMode()
        }

        return refs
    }

    companion object {
        private val DESCRIPTOR = KotlinLightProjectDescriptor.INSTANCE
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
