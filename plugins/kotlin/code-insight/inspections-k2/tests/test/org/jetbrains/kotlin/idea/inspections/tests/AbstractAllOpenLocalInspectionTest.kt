// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.inspections.tests

import org.jetbrains.kotlin.idea.fir.extensions.KotlinK2BundledCompilerPlugins
import org.jetbrains.kotlin.idea.k2.hints.compilerPlugins.withCompilerPlugin
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture

/**
 * Local inspections test version with enabled `all-open` compiler plugin.
 *
 * The test is only generated for K2, so it doesn't use K2-specific directives because of only one test data version.
 * The predefined annotation class `@Open` that is passed to the all-open plugin options is added automatically and is not customizable.
 */
abstract class AbstractAllOpenLocalInspectionTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, defaultDescriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance())

    /**
     * Runs the local inspection test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(path: String) {
        fixture.configureByText("Open.kt", "annotation class Open")
        fixture.module.withCompilerPlugin(
            KotlinK2BundledCompilerPlugins.ALL_OPEN_COMPILER_PLUGIN,
            "plugin:org.jetbrains.kotlin.allopen:annotation=Open"
        ) {
            LocalInspectionTester(fixture).doTest(path)
        }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance())
    }
}
