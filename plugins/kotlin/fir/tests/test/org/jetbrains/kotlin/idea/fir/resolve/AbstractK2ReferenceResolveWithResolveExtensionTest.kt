// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.resolve

import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.resolve.extensions.KaResolveExtensionProvider
import org.jetbrains.kotlin.idea.fir.extensions.KtResolveExtensionProviderForTests
import org.jetbrains.kotlin.idea.resolve.KotlinReferenceResolveTester
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import java.io.File

/**
 * Runs the reference resolve tests of [KotlinReferenceResolveTester] for declarations of [KtResolveExtensionProviderForTests].
 * Each test adds a `data.xml` file with the declarations to the project.
 */
abstract class AbstractK2ReferenceResolveWithResolveExtensionTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    @BeforeEach
    fun setUpResolveExtension() {
        myFixture.addFileToProject("data.xml", """
             <xml>
                <package>generated.pckg</package>
                <function name = "aaaa"/>
                <function name = "bbbb"/>
                <class name = "CCCC">
                    <function name = "dddd"/>
                </class>
            </xml>
        """.trimIndent())

        @OptIn(KaExperimentalApi::class)
        myFixture.project.extensionArea.getExtensionPoint(KaResolveExtensionProvider.EP_NAME)
            .registerExtension(KtResolveExtensionProviderForTests(), myFixture.testRootDisposable)
    }

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ KotlinReferenceResolveTester(myFixture).doTest(File(it)) }, javaClass, testDataFilePath)
    }

    @AfterEach
    fun invalidateProjectCaches() {
        myFixture.project.invalidateCaches()
    }

    private companion object {
        val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceFullJdk()
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
