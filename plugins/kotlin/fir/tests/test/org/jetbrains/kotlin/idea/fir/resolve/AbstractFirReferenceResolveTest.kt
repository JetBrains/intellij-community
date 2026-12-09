// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.resolve

import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.OrderRootType
import org.jetbrains.kotlin.idea.resolve.KotlinReferenceResolveTester
import org.jetbrains.kotlin.idea.test.KotlinLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.PluginTestCaseBase
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import java.io.File

/**
 * Runs the reference resolve tests of [KotlinReferenceResolveTester] on a module with a full JDK without sources and the Kotlin runtime.
 */
abstract class AbstractFirReferenceResolveTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = FIR_REFERENCE_RESOLVE_PROJECT_DESCRIPTOR)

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
        val projectFixture = kotlinProjectFixture(FIR_REFERENCE_RESOLVE_PROJECT_DESCRIPTOR)
    }
}

/**
 * The descriptor of [AbstractFirReferenceResolveTest]: a full JDK without sources and the Kotlin runtime.
 */
internal val FIR_REFERENCE_RESOLVE_PROJECT_DESCRIPTOR: KotlinLightProjectDescriptor = object : KotlinWithJdkAndRuntimeLightProjectDescriptor() {
    override fun getSdk(): Sdk = PluginTestCaseBase.fullJdk().clone().apply {
        sdkModificator.apply {
            name = "Full JDK without sources"
            removeRoots(OrderRootType.SOURCES)
            applyChangesWithoutWriteAction()
        }
    }
}
