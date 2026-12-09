// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.searcheverywhere

import com.intellij.ide.actions.searcheverywhere.SEResultsEqualityProvider.SEEqualElementsActionType.DoNothing
import com.intellij.ide.actions.searcheverywhere.SEResultsEqualityProvider.SEEqualElementsActionType.Replace
import com.intellij.ide.actions.searcheverywhere.SEResultsEqualityProvider.SEEqualElementsActionType.Skip
import com.intellij.ide.actions.searcheverywhere.SearchEverywhereFoundElementInfo
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.parentOfType
import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.fixtures.JavaLightProjectDescriptors
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.asJava.findFacadeClass
import org.jetbrains.kotlin.asJava.toLightClass
import org.jetbrains.kotlin.idea.searcheverywhere.KtSearchEverywhereEqualityProvider
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * @see org.jetbrains.kotlin.idea.searcheverywhere.KtSearchEverywhereEqualityProvider
 */
abstract class KtSearchEverywhereEqualityProviderTest {
    protected val myFixture by lightJavaCodeInsightFixture(projectFixture)

    @TestApplication
    class KtFileAndKtClass : KtSearchEverywhereEqualityProviderTest() {
        @Test
        fun `test KtFile and KtClass should be deduplicated`() {
            doTest({ it.ktFile to it.ktClass }, expectedToRemove = { it.ktFile })
        }

        @Test
        fun `test KtFile and KtClass should be deduplicated even when facade class exists`() {
            doTest({ it.ktFile to it.ktClass }, expectedToRemove = { it.ktFile }, withFacade = true)
        }

        @Test
        fun `test KtFile and KtClass shouldnt be deduplicated if filename doesnt match`() {
            doTest({ it.ktFile to it.ktClass }, expectedToRemove = { null }, filename = "Bar.kt")
        }
    }

    @TestApplication
    class KtFileAndKtClassForFacade : KtSearchEverywhereEqualityProviderTest() {
        @Test
        fun `test KtFile and KtClassForFacade should be deduplicated`() {
            doTest({ it.ktFile to it.facadeClass }, expectedToRemove = { it.facadeClass }, withFacade = true)
        }

        @Test
        fun `test KtFile and KtClassForFacade shouldnt be deduplicated when non default JvmName is used`() {
            doTest({ it.ktFile to it.facadeClass }, expectedToRemove = { null }, withFacade = true, facadeName = "Bar")
        }
    }

    @TestApplication
    class KtClassAndKtClassForFacade : KtSearchEverywhereEqualityProviderTest() {
        @Test
        fun `test KtClass and KtClassForFacade should be deduplicated`() {
            doTest({ it.ktClass to it.facadeClass }, expectedToRemove = { it.facadeClass }, withFacade = true)
        }

        @Test
        fun `test KtClass and KtClassForFacade shouldnt be deduplicated when non default JvmName is used`() {
            doTest({ it.ktClass to it.facadeClass }, expectedToRemove = { null }, withFacade = true, facadeName = "Bar")
        }

        @Test
        fun `test KtClass and KtClassForFacade shouldnt be deduplicated if filename doesnt match`() {
            doTest({ it.ktClass to it.facadeClass }, expectedToRemove = { null }, withFacade = true, filename = "Bar.kt")
        }
    }

    @TestApplication
    class NativePsiAndUlc : KtSearchEverywhereEqualityProviderTest() {
        @Test
        fun `test ulc should be skipped`() {
            doTest({ it.ktClass to it.ktClass.ulc }, expectedToRemove = { it.ktClass.ulc })
        }

        @Test
        fun `test ktClassUlc and ktFile should be deduplicated`() {
            doTest({ it.ktFile to it.ktClass.ulc }, expectedToRemove = { it.ktFile })
        }

        @Test
        fun `test ktClassUlc and KtClassForFacade should be deduplicated`() {
            doTest({ it.facadeClass to it.ktClass.ulc }, withFacade = true, expectedToRemove = { it.facadeClass })
        }
    }

    @TestApplication
    class EqualElements : KtSearchEverywhereEqualityProviderTest() {
        @Test
        fun `test equals KtClass and KtClass should be skipped`() {
            doTest({ it.ktClass to it.ktClass }, expectedToRemove = { null })
        }

        @Test
        fun `test equals KtClassUlc and KtClassUlc should be skipped`() {
            doTest({ it.ktClass.ulc to it.ktClass.ulc }, expectedToRemove = { null })
        }

        @Test
        fun `test equals KtClassForFacade and KtClassForFacade should be skipped`() {
            doTest({ it.facadeClass to it.facadeClass }, withFacade = true, expectedToRemove = { null })
        }

        @Test
        fun `test equals KtFile and KtFile should be skipped`() {
            doTest({ it.ktFile to it.ktFile }, expectedToRemove = { null })
        }
    }

    protected val KtClassOrObject.ulc
        get() = this.toLightClass()!!

    protected val PsiFile.ktFile
        get() = findElementAt(myFixture.caretOffset)?.parentOfType<KtFile>()!!

    protected val PsiFile.ktClass
        get() = findElementAt(myFixture.caretOffset)?.parentOfType<KtClass>()!!

    protected val PsiFile.facadeClass
        get() = findElementAt(myFixture.caretOffset)?.parentOfType<KtFile>()!!.findFacadeClass()!!

    protected fun doTest(
        items: (file: PsiFile) -> Pair<PsiElement, PsiElement>,
        expectedToRemove: (file: PsiFile) -> PsiElement?,
        filename: String = "Foo.kt",
        facadeName: String? = null,
        withFacade: Boolean = false,
    ) {
        val psiFile = myFixture.configureByText(
            filename,
            """
                ${facadeName?.let { """@file:JvmName("$facadeName")""" } ?: ""}
                ${if (withFacade) "fun foo() = Unit // Force to create KtLightClassForFacade" else ""}
                class F<caret>oo
            """.trimIndent()
        )

        runReadAction {
            val (x, y) = items(psiFile)

            val action1 = KtSearchEverywhereEqualityProvider().compareItemsCollection(
                newItem = SearchEverywhereFoundElementInfo(x, 0, null),
                alreadyFoundItems = listOf(SearchEverywhereFoundElementInfo(y, 0, null))
            )
            val action2 = KtSearchEverywhereEqualityProvider().compareItemsCollection(
                newItem = SearchEverywhereFoundElementInfo(y, 0, null),
                alreadyFoundItems = listOf(SearchEverywhereFoundElementInfo(x, 0, null))
            )
            if (action1 == DoNothing || action2 == DoNothing) assertTrue(action1 == DoNothing && action2 == DoNothing)
            if (x === y) {
                assertTrue(action1 == Skip)
                assertTrue(action2 == Skip)
            } else {
                if (action1 == Skip) assertTrue(action2 is Replace)
                if (action2 == Skip) assertTrue(action1 is Replace)
            }

            val actualRemoved = listOf(action1, action2)
                .filterIsInstance<Replace>()
                .flatMapTo(mutableSetOf()) { it.toBeReplaced }
                .map { it.element as PsiElement }
                .singleOrNull()
            assertEquals(expectedToRemove(myFixture.file), actualRemoved)
        }
    }

    @TestApplication
    class JavaSourceAndLibraryClass : KtSearchEverywhereEqualityProviderTest() {
        @Test
        fun `test java source class and java library class with same FQN shouldnt be deduplicated`() {
            val sourceClass = myFixture.addClass("package java.util; public class ArrayList {}")
            runReadAction {
                val project = myFixture.project
                val libraryClass = JavaPsiFacade.getInstance(project)
                    .findClasses("java.util.ArrayList", GlobalSearchScope.allScope(project))
                    .single { it != sourceClass }

                val action1 = KtSearchEverywhereEqualityProvider().compareItemsCollection(
                    newItem = SearchEverywhereFoundElementInfo(sourceClass, 0, null),
                    alreadyFoundItems = listOf(SearchEverywhereFoundElementInfo(libraryClass, 0, null))
                )
                val action2 = KtSearchEverywhereEqualityProvider().compareItemsCollection(
                    newItem = SearchEverywhereFoundElementInfo(libraryClass, 0, null),
                    alreadyFoundItems = listOf(SearchEverywhereFoundElementInfo(sourceClass, 0, null))
                )
                assertEquals(DoNothing, action1)
                assertEquals(DoNothing, action2)
            }
        }
    }

    @TestApplication
    class KotlinClassesWithSameFqName : KtSearchEverywhereEqualityProviderTest() {
        @Test
        fun `test expect class and actual class shouldnt be deduplicated`() {
            val expectFile = myFixture.addFileToProject("common/Foo.kt", "package one\nexpect class Foo") as KtFile
            val actualFile = myFixture.addFileToProject("jvm/Foo.kt", "package one\nactual class Foo") as KtFile
            runReadAction {
                val expectClass = expectFile
                    .declarations.single() as KtClass
                val actualClass = actualFile
                    .declarations.single() as KtClass

                val action1 = KtSearchEverywhereEqualityProvider().compareItemsCollection(
                    newItem = SearchEverywhereFoundElementInfo(expectClass, 0, null),
                    alreadyFoundItems = listOf(SearchEverywhereFoundElementInfo(actualClass, 0, null))
                )
                val action2 = KtSearchEverywhereEqualityProvider().compareItemsCollection(
                    newItem = SearchEverywhereFoundElementInfo(actualClass, 0, null),
                    alreadyFoundItems = listOf(SearchEverywhereFoundElementInfo(expectClass, 0, null))
                )
                assertEquals(DoNothing, action1)
                assertEquals(DoNothing, action2)
            }
        }
    }

    companion object {
        private val projectFixture = lightJavaProjectFixture(JavaLightProjectDescriptors.JAVA_LATEST)
    }
}
