// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.imports

import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import org.jetbrains.kotlin.ImportsTestResult
import org.jetbrains.kotlin.doImportsTest
import org.jetbrains.kotlin.idea.base.test.executeOnPooledThreadInReadAction
import org.jetbrains.kotlin.idea.imports.KotlinFirImportOptimizer
import org.jetbrains.kotlin.idea.test.KotlinStdJSProjectDescriptor
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand

/**
 * Runs the optimize imports test of [testPath] on [fixture] with [doImportsTest].
 * Without a directive, the test uses no star imports.
 */
private fun doOptimizeImportsTest(fixture: JavaCodeInsightTestFixture, testPath: String) {
    doImportsTest(fixture, testPath, nameCountToUseStarImportDefault = Integer.MAX_VALUE, runInWriteCommand = false) { file ->
        val optimizer = executeOnPooledThreadInReadAction {
            KotlinFirImportOptimizer().processFile(file)
        }

        fixture.project.executeWriteCommand("") {
            optimizer.run()
        }
        ImportsTestResult(userNotificationInfo = optimizer.userNotificationInfo)
    }
}

/**
 * Runs the optimize imports tests in a module with the full JDK and the Kotlin standard library.
 */
abstract class AbstractK2JvmOptimizeImportsTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doOptimizeImportsTest(myFixture, it) }, javaClass, testDataFilePath)
    }

    private companion object {
        val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceFullJdk()
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}

/**
 * Runs the optimize imports tests in a Kotlin/JS module.
 */
abstract class AbstractK2JsOptimizeImportsTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = KotlinStdJSProjectDescriptor)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doOptimizeImportsTest(myFixture, it) }, javaClass, testDataFilePath)
    }

    private companion object {
        val projectFixture = kotlinProjectFixture(KotlinStdJSProjectDescriptor)
    }
}
