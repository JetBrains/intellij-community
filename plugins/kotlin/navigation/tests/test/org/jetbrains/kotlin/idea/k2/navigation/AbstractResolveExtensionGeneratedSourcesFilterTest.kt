// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.navigation

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiReference
import com.intellij.psi.xml.XmlFile
import org.intellij.lang.annotations.Language
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.resolve.extensions.KaResolveExtensionProvider
import org.jetbrains.kotlin.idea.fir.extensions.KtResolveExtensionProviderForTests
import org.jetbrains.kotlin.idea.navigation.KotlinResolveExtensionGeneratedSourcesFilter
import org.jetbrains.kotlin.idea.resolve.ExpectedResolveData
import org.jetbrains.kotlin.idea.resolve.KotlinReferenceResolveTester
import org.jetbrains.kotlin.idea.resolve.checkIsReferenceTo
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import java.io.File

/**
 * Runs the reference resolve tests of [KotlinReferenceResolveTester] for declarations of [KtResolveExtensionProviderForTests].
 * The tests check that [KotlinResolveExtensionGeneratedSourcesFilter] maps each resolved element to the `data.xml` file of the test.
 */
abstract class AbstractResolveExtensionGeneratedSourcesFilterTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    private lateinit var xmlFile: XmlFile
    private val filter = KotlinResolveExtensionGeneratedSourcesFilter()

    @BeforeEach
    fun setUpResolveExtension() {
        @Language("xml")
        val xmlFile = myFixture.addFileToProject("data.xml", """
            <xml>
                <package>generated</package>
                <function name='generatedTopLevelFun'/>
                <class name='GeneratedClass'>
                    <function name='generatedMemberFun'/>
                </class>
            </xml>
        """.trimIndent()) as XmlFile
        this.xmlFile = xmlFile

        @OptIn(KaExperimentalApi::class)
        myFixture.project.extensionArea.getExtensionPoint(KaResolveExtensionProvider.EP_NAME)
            .registerExtension(KtResolveExtensionProviderForTests(), myFixture.testRootDisposable)
    }

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({
            KotlinReferenceResolveTester(myFixture, checkResolvedTo = ::checkResolvedToGeneratedSource).doTest(File(it))
        }, javaClass, testDataFilePath)
    }

    private fun checkResolvedToGeneratedSource(resolveData: ExpectedResolveData, reference: PsiReference, element: PsiElement) {
        checkIsReferenceTo(resolveData, reference, element)

        assertTrue(filter.isGeneratedSource(element.containingFile.virtualFile, myFixture.project))
        val navTargets = filter.getOriginalElements(element)
        assertFalse(navTargets.isEmpty())
        navTargets.forEach {
            assertSame(xmlFile, it.containingFile)
        }
    }

    private companion object {
        val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceWithStdlibJdk8()
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
