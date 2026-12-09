// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.findUsages

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.psi.PsiElement
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.common.runAllSuspend
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.findUsages.findUsages
import org.jetbrains.kotlin.findUsages.findUsagesMockLibraryFacility
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class KotlinFindUsagesWithLibraryCustomTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    private val mockLibraryFacility = findUsagesMockLibraryFacility(javaClass, isWithSourcesTestData = false)

    @BeforeEach
    fun setUpMockLibrary(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
        withContext(Dispatchers.EDT) { mockLibraryFacility.setUp(myFixture.module) }
    }

    @AfterEach
    fun tearDownMockLibrary(): Unit = timeoutRunBlocking {
        runAllSuspend(
            { myFixture.project.invalidateCaches() },
            { withContext(Dispatchers.EDT) { mockLibraryFacility.tearDown(myFixture.module) } },
        )
    }

    @Test
    fun testFindUsagesForLocalClassProperty(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
        val ktParameter = findElementInLibrary<KtParameter>("localClassProperty")
        val usages = findUsages(readAction { ktParameter.originalElement }, null, false, myFixture.project)
        assertEquals(2, usages.size)
    }

    @Test
    fun testFindUsagesForPrivateClass(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
        val privateClass = findElementInLibrary<KtClassOrObject>("PrivateLibraryClass")

        val usages = findUsages(privateClass, null, false, myFixture.project)
        assertEquals(
            listOf(
                "PrivateLibraryClass (class org.jetbrains.kotlin.idea.references.impl.KaBaseSimpleNameReference)",
                "library.PrivateLibraryClass (class com.intellij.psi.impl.source.PsiJavaCodeReferenceElementImpl)",
            ),
            readAction { usages.map { it.toString() } }.sorted(),
        )
    }

    @Test
    fun testFindUsagesForConstructorProperty(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
        myFixture.addFileToProject("usage.kt", """
            package usage
            import library.*
            fun test(v: WithConstructorProperty) {
                val p = v.constrProp
            }
        """.trimIndent())
        val constructorProperty = findElementInLibrary<KtParameter>("constrProp")

        val usageInfos = findUsages(constructorProperty, null, false, myFixture.project)
        val usages = readAction { usageInfos.map { it.file?.name } }
        assertEquals(
            listOf("usage.kt"),
            usages.map { it.toString() }.sorted(),
        )
    }

    private suspend inline fun <reified T : PsiElement> findElementInLibrary(text: String): T = readAction {
        val project = myFixture.project
        val libraryFile = FilenameIndex.getFilesByName(project, "library.kt", GlobalSearchScope.everythingScope(project)).first()
        val indexOf = libraryFile.text.indexOf(text)
        libraryFile.findElementAt(indexOf)!!.getStrictParentOfType<T>()!!
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceNoSources()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
