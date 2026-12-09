// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.presentation

import com.intellij.ide.IconProvider
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.util.Iconable
import com.intellij.psi.PsiElement
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.KotlinIconProvider
import org.jetbrains.kotlin.idea.presentation.KotlinDefaultNamedDeclarationPresentation
import org.jetbrains.kotlin.idea.presentation.KotlinFunctionPresentation
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.awt.Component
import java.awt.Graphics
import javax.swing.Icon
import kotlin.time.Duration.Companion.minutes

@TestApplication
class DeclarationPresentersTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testGetIconWithNoExtraIconProviders(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        myFixture.configureByText("Foo.kt", "class <caret>Foo")
        val element = readAction { myFixture.elementAtCaret as KtNamedDeclaration }

        withContext(Dispatchers.EDT) {
            val firstProvider = IconProvider.EXTENSION_POINT_NAME.findFirstAssignableExtension(KotlinIconProvider::class.java)!!
            val expectedIcon = firstProvider.getIcon(element, Iconable.ICON_FLAG_VISIBILITY or Iconable.ICON_FLAG_READ_STATUS)

            assertEquals(expectedIcon, KotlinDefaultNamedDeclarationPresentation(element).getIcon(false))
        }
    }

    @Test
    fun testGetIconWithAdditionalIconProvider(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        myFixture.configureByText("Foo.kt", "class <caret>Foo")
        val element = readAction { myFixture.elementAtCaret as KtNamedDeclaration }

        withContext(Dispatchers.EDT) {
            val defaultIcon = KotlinDefaultNamedDeclarationPresentation(element).getIcon(false)

            val iconProvider = object : KotlinIconProvider() {
                override fun isMatchingExpected(declaration: KtDeclaration) = false
                var icon: Icon? = null
                override fun getIcon(psiElement: PsiElement, flags: Int) = icon
            }

            val fakeIcon: Icon = object : Icon {
                override fun paintIcon(c: Component?, g: Graphics?, x: Int, y: Int) {}
                override fun getIconWidth() = 0
                override fun getIconHeight() = 0
            }

            IconProvider.EXTENSION_POINT_NAME.point.registerExtension(iconProvider, LoadingOrder.FIRST, myFixture.testRootDisposable)

            iconProvider.icon = fakeIcon
            assertEquals(fakeIcon, KotlinDefaultNamedDeclarationPresentation(element).getIcon(false))

            iconProvider.icon = null
            assertEquals(defaultIcon, KotlinDefaultNamedDeclarationPresentation(element).getIcon(false))
        }
    }

    @Test
    fun testConstructorPresentationWithQualifiedParameterType() {
        myFixture.configureByText(
            "Test.kt",
            """
            object Wrapper {
                enum class TestTypes { One, Two }
            }

            class <caret>Test(
                id: String,
                colors: Set<String>,
                types: Set<Wrapper.TestTypes>,
            )
            """.trimIndent()
        )
        val classElement = runReadAction { myFixture.elementAtCaret as KtNamedDeclaration }
        val presentableText = runReadAction {
            val primaryConstructor = (classElement as org.jetbrains.kotlin.psi.KtClass).primaryConstructor!!
            val presentation = KotlinFunctionPresentation(primaryConstructor)
            presentation.presentableText
        }

        // Should not be cropped/mangled when parameter type contains a dot
        assertEquals(
            "Test(String, Set<String>, Set<Wrapper.TestTypes>)",
            presentableText
        )
    }

    @Test
    fun testFunctionPresentationWithQualifiedParameterType() {
        myFixture.configureByText(
            "Test.kt",
            """
            object Wrapper {
                enum class TestTypes { One, Two }
            }

            fun <caret>foo(types: Set<Wrapper.TestTypes>) {}
            """.trimIndent()
        )
        val function = runReadAction { myFixture.elementAtCaret as KtFunction }
        val presentableText = runReadAction {
            val presentation = KotlinFunctionPresentation(function)
            presentation.presentableText
        }

        // Should not be cropped/mangled when parameter type contains a dot
        assertEquals("foo(Set<Wrapper.TestTypes>)", presentableText)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
