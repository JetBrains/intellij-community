// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.resolve

import org.jetbrains.kotlin.idea.resolve.SERIALIZATION_COMPILER_PLUGIN
import org.jetbrains.kotlin.idea.resolve.doReferenceResolveWithCompilerPluginInSourceTest
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import java.io.File

/**
 * Runs the tests of [doReferenceResolveWithCompilerPluginInSourceTest] with the kotlinx serialization compiler plugin.
 */
abstract class AbstractFirReferenceResolveWithCompilerPluginsInSourceTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test of the directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({
            doReferenceResolveWithCompilerPluginInSourceTest(myFixture, File(it), listOf(SERIALIZATION_COMPILER_PLUGIN))
        }, javaClass, testDataFilePath)
    }

    private companion object {
        val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceWithStdlibJdk8()
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
