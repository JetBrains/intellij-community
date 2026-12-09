// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.findUsages

import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.usages.PsiElementUsageTarget
import com.intellij.usages.UsageTargetUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPrimaryConstructor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class KotlinFindUsagesTargetTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testPrimaryConstructorValProperty(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTestPosition("class Foo(<caret>val x: Int)")
    }

    @Test
    fun testPrimaryConstructorVarProperty(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTestPosition("class Foo(<caret>var x: Int)")
    }

    @Test
    fun testPrimaryConstructorParam(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        myFixture.configureByText("Foo.kt", "class Foo(<caret>x: Int)")
        val targets = withContext(Dispatchers.EDT) {
            val dataContext = (myFixture.editor as EditorEx).getDataContext()
            val editor = CommonDataKeys.EDITOR.getData(dataContext)
            val psiFile = CommonDataKeys.PSI_FILE.getData(dataContext)
            val psiElement = CommonDataKeys.PSI_ELEMENT.getData(dataContext)
            UsageTargetUtil.findUsageTargets(editor, psiFile, psiElement)
        }
        assertNotNull(targets)
        assertEquals(1, targets!!.size)
        assertInstanceOf(PsiElementUsageTarget::class.java, targets[0])
        readAction {
            val element = (targets[0] as PsiElementUsageTarget).element
            assertTrue(element is KtParameter)
            assertEquals("x", (element as KtParameter).name)
        }
    }

    private suspend fun doTestPosition(fileText: String) {
        myFixture.configureByText("Foo.kt", fileText)
        val targets = withContext(Dispatchers.EDT) {
            val dataContext = (myFixture.editor as EditorEx).getDataContext()
            val editor = CommonDataKeys.EDITOR.getData(dataContext)
            val psiFile = CommonDataKeys.PSI_FILE.getData(dataContext)
            val psiElement = CommonDataKeys.PSI_ELEMENT.getData(dataContext)
            UsageTargetUtil.findUsageTargets(editor, psiFile, psiElement)
        }
        assertNotNull(targets)
        assertEquals(1, targets!!.size)
        assertInstanceOf(PsiElementUsageTarget::class.java, targets[0])
        readAction {
            val element = (targets[0] as PsiElementUsageTarget).element
            assertTrue(element is KtPrimaryConstructor)
            assertEquals("Foo", (element.parent as KtClass).name)
        }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
