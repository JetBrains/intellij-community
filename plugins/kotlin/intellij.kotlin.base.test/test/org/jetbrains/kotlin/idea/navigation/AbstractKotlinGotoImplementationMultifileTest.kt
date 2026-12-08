// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.navigation

import com.intellij.openapi.application.ReadAction
import com.intellij.testFramework.runInEdtAndGet
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import java.io.File
import kotlin.io.path.Path

/**
 * Runs the "Go to Implementation" tests on a Kotlin file and a Java file with the same name.
 * The first file holds the caret and the `// REF:` lines of the expected targets.
 */
abstract class AbstractKotlinGotoImplementationMultifileTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs [test] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String, test: (String) -> Unit) {
        KotlinTestUtils.runTest({ test(it) }, javaClass, testDataFilePath)
    }

    /**
     * Opens the Kotlin file of [path] first, then the Java file. A test with the `IGNORE_K2` directive must fail.
     */
    protected fun doKotlinJavaTest(path: String) {
        IgnoreTests.runTestIfNotDisabledByFileDirective(Path(path), IgnoreTests.DIRECTIVES.IGNORE_K2) {
            val testName = File(path).nameWithoutExtension
            doMultiFileTest("$testName.kt", "$testName.java")
        }
    }

    /**
     * Opens the Java file of [path] first, then the Kotlin file.
     */
    protected fun doJavaKotlinTest(path: String) {
        val testName = File(path).nameWithoutExtension
        doMultiFileTest("$testName.java", "$testName.kt")
    }

    private fun doMultiFileTest(vararg fileNames: String) {
        fixture.configureByFiles(*fileNames)
        val gotoData = runInEdtAndGet { NavigationTestUtils.invokeGotoImplementations(fixture.editor, fixture.file) }
        ReadAction.computeBlocking<Unit, RuntimeException> { NavigationTestUtils.assertGotoDataMatching(fixture.editor, gotoData) }
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}