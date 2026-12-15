// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.searcheverywhere

import com.intellij.openapi.application.readAction
import com.intellij.platform.searchEverywhere.SeItem
import com.intellij.platform.searchEverywhere.SeItemDataFactory
import com.intellij.platform.searchEverywhere.SeProviderIdUtils
import com.intellij.platform.searchEverywhere.SeSessionImpl
import com.intellij.platform.searchEverywhere.equalityProviders.SeEqualityChecker
import com.intellij.platform.searchEverywhere.impl.SeItemRegistry
import com.intellij.platform.searchEverywhere.presentations.SeAdaptedItemEmptyPresentation
import com.intellij.platform.searchEverywhere.presentations.SeItemPresentation
import com.intellij.platform.searchEverywhere.toProviderId
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.parentOfType
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.JavaLightProjectDescriptors
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.asJava.findFacadeClass
import org.jetbrains.kotlin.asJava.toLightClass
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * Checks which of two found elements Search Everywhere shows.
 * Each test gives the elements to [SeEqualityChecker] in both orders, because the providers of a tab can find them in any order.
 *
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
    ): Unit = timeoutRunBlocking {
        val psiFile = myFixture.configureByText(
            filename,
            """
                ${facadeName?.let { """@file:JvmName("$facadeName")""" } ?: ""}
                ${if (withFacade) "fun foo() = Unit // Force to create KtLightClassForFacade" else ""}
                class F<caret>oo
            """.trimIndent()
        )

        val (x, y) = readAction { items(psiFile) }
        val removed = readAction { expectedToRemove(psiFile) }
        assertShownElements(x, y) { order -> order.distinct().filter { it != removed } }
    }

    /**
     * Gives [x] and [y] to [SeEqualityChecker] in both orders.
     * Checks that the results show the elements that [expected] returns for each order, in the order in which they come.
     */
    protected suspend fun assertShownElements(
        x: PsiElement,
        y: PsiElement,
        expected: (order: List<PsiElement>) -> List<PsiElement> = { it },
    ) {
        for (order in listOf(listOf(x, y), listOf(y, x))) {
            assertEquals(expected(order), shownElements(order), "The order: $order")
        }
    }

    /**
     * Gives [elements] to a new [SeEqualityChecker] one by one, as a provider finds them, and returns the elements that stay in the results.
     * The checker asks all the registered equality providers, as in the popup.
     */
    private suspend fun shownElements(elements: List<PsiElement>): List<PsiElement> {
        val session = SeSessionImpl(UUID.randomUUID().toString())
        try {
            val checker = SeEqualityChecker()
            val elementsByUuid = LinkedHashMap<String, PsiElement>()
            for (element in elements) {
                val itemData = SeItemDataFactory().createItemData(
                    session, UUID.randomUUID().toString(), PsiElementItem(element), PROVIDER_ID.toProviderId(), emptyMap()
                )!!
                val checkedItemData = checker.checkAndUpdateIfNeeded(itemData) ?: continue
                checkedItemData.uuidsToReplace.forEach(elementsByUuid::remove)
                elementsByUuid[checkedItemData.uuid] = element
            }
            return elementsByUuid.values.toList()
        } finally {
            SeItemRegistry.getInstance().closeSession(session)
        }
    }

    @TestApplication
    class JavaSourceAndLibraryClass : KtSearchEverywhereEqualityProviderTest() {
        @Test
        fun `test java source class and java library class with same FQN shouldnt be deduplicated`(): Unit = timeoutRunBlocking {
            val sourceClass = myFixture.addClass("package java.util; public class ArrayList {}")
            val libraryClass = readAction {
                val project = myFixture.project
                JavaPsiFacade.getInstance(project)
                    .findClasses("java.util.ArrayList", GlobalSearchScope.allScope(project))
                    .single { it != sourceClass }
            }
            assertShownElements(sourceClass, libraryClass)
        }
    }

    @TestApplication
    class KotlinClassesWithSameFqName : KtSearchEverywhereEqualityProviderTest() {
        @Test
        fun `test expect class and actual class shouldnt be deduplicated`(): Unit = timeoutRunBlocking {
            val expectFile = myFixture.addFileToProject("common/Foo.kt", "package one\nexpect class Foo") as KtFile
            val actualFile = myFixture.addFileToProject("jvm/Foo.kt", "package one\nactual class Foo") as KtFile
            val (expectClass, actualClass) = readAction {
                expectFile.declarations.single() as KtClass to actualFile.declarations.single() as KtClass
            }
            assertShownElements(expectClass, actualClass)
        }
    }

    companion object {
        private val projectFixture = lightJavaProjectFixture(JavaLightProjectDescriptors.JAVA_LATEST)

        /** The id of the provider of each test item. The items of one provider have the same priority. */
        private const val PROVIDER_ID = SeProviderIdUtils.CLASSES_ID
    }
}

/** An item that holds [rawObject]. All test items have the same weight. */
private class PsiElementItem(override val rawObject: PsiElement) : SeItem {
    override fun weight(): Int = 0
    override suspend fun presentation(): SeItemPresentation = SeAdaptedItemEmptyPresentation(isMultiSelectionSupported = false)
}
