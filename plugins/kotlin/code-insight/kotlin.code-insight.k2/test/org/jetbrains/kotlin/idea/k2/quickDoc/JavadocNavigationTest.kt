// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.quickDoc

import com.intellij.codeInsight.documentation.DocumentationManagerProtocol
import com.intellij.lang.documentation.ide.impl.DocumentationManager
import com.intellij.lang.documentation.psi.psiDocumentationTargets
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.documentation.impl.resolveLinkToTarget
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiElement
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

@TestApplication
class JavadocNavigationTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    @AfterEach
    fun tearDown() {
        runInEdtAndWait { myFixture.project.invalidateCaches() }
    }

    @Test
    fun testLinkFromPackage() {
        val file = myFixture.configureByText(
            KotlinFileType.INSTANCE, """package foo.bar 
            | class A
            | """.trimMargin()
        ) as KtFile
        val psiPackage = runReadAction { JavaPsiFacade.getInstance(myFixture.project).findPackage(file.packageFqName.asString())!! }
        val target = psiTarget(psiPackage)
        val destination = navigateViaInlineLink(DocumentationManagerProtocol.PSI_ELEMENT_PROTOCOL + "foo.bar.A", target)
        assertNotNull(destination, "The link isn't resolved")
        assertEquals("A", runReadAction { (destination!!.parent as? KtClass)?.name })
    }

    @Test
    fun testLinkForClass() {
        myFixture.configureByText(
            KotlinFileType.INSTANCE, """ 
            | interface A { fun foo() }
            | """.trimMargin()
        ) as KtFile
        val inheritor = myFixture.addClass(
            """class B implements A {
            |  @Override void foo() {}
            |}""".trimMargin()
        )
        val target = psiTarget(inheritor)
        val destination = navigateViaInlineLink(DocumentationManagerProtocol.PSI_ELEMENT_PROTOCOL + "A", target)
        assertNotNull(destination, "The link isn't resolved")
        assertEquals("A", runReadAction { (destination!!.parent as? KtClass)?.name })
    }

    @Test
    fun testLinkForFunction() {
        myFixture.configureByText(
            KotlinFileType.INSTANCE, """ 
            | interface A { fun foo() }
            | """.trimMargin()
        ) as KtFile
        val inheritor = myFixture.addClass(
            """class B implements A {
            |  @Override void foo() {}
            |}""".trimMargin()
        )
        val target = psiTarget(runReadAction { inheritor.methods[0] })
        val destination = navigateViaInlineLink(DocumentationManagerProtocol.PSI_ELEMENT_PROTOCOL + "A#foo()", target)
        assertNotNull(destination, "The link isn't resolved")
        assertEquals("foo", runReadAction { (destination!!.parent as? KtNamedFunction)?.name })
    }

    fun psiTarget(element: PsiElement): DocumentationTarget {
        val targets = timeoutRunBlocking {
            readAction {
                psiDocumentationTargets(element, null)
            }
        }
        assertFalse(targets.isEmpty())
        return targets.first()
    }

    private fun navigateViaInlineLink(url: String, target: DocumentationTarget): PsiElement? {
        val resolvedPointer = timeoutRunBlocking {
            resolveLinkToTarget(readAction { target.createPointer() }, url)
        } ?: return null

        timeoutRunBlocking {
            val navigation = CompletableDeferred<Unit>()
            withContext(Dispatchers.EDT) {
                myFixture.editor.caretModel.addCaretListener(object : CaretListener {
                    override fun caretPositionChanged(event: CaretEvent) {
                        navigation.complete(Unit)
                    }
                }, myFixture.testRootDisposable)
                DocumentationManager.getInstance(myFixture.project).navigateInlineLink(url) { target }
            }
            navigation.await()
        }

        val navigatable = runReadAction { resolvedPointer.dereference()?.navigatable } ?: return null
        runInEdtAndWait {
            if (navigatable.canNavigate()) navigatable.navigate(true)
        }

        return runReadAction { myFixture.file.findElementAt(myFixture.editor.caretModel.offset) }
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
