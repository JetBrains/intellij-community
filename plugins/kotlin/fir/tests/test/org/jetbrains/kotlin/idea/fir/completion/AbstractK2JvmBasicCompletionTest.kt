// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.completion

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import org.jetbrains.kotlin.idea.completion.test.KotlinCompletionTester
import org.jetbrains.kotlin.idea.completion.test.KotlinJdkAndLibraryProjectDescriptorOnJdk18
import org.jetbrains.kotlin.idea.completion.test.addClassesMissingInMockJdk18
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the K2 basic completion tests of [KotlinCompletionTester] on the JVM, with the mock JDK 1.8 and the Kotlin runtime.
 * A test reads the `.fir` file of the test when it exists. A test file with `IGNORE_K2` must fail.
 * Each lookup item must be serializable for the Kotlin LSP, see [SerializabilityChecker].
 */
abstract class AbstractK2JvmBasicCompletionTest {
    protected val myFixture: LightJavaCodeInsightTestFixture
            by kotlinLightCodeInsightFixture(projectFixture, descriptor = KotlinJdkAndLibraryProjectDescriptorOnJdk18)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ timeoutRunBlocking(timeout = 1.minutes) { doK2JvmBasicCompletionTest(myFixture, File(it)) } }, javaClass, testDataFilePath)
    }

    @AfterEach
    fun invalidateProjectCaches() {
        myFixture.project.invalidateCaches()
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinJdkAndLibraryProjectDescriptorOnJdk18)
    }
}

/**
 * Runs the K2 JVM basic completion test of [testPath] on [fixture], as [AbstractK2JvmBasicCompletionTest] describes it.
 * The test first adds the classes that the mock JDK 1.8 does not have.
 */
internal suspend fun doK2JvmBasicCompletionTest(fixture: LightJavaCodeInsightTestFixture, testPath: File) {
    val testFile = k2CompletionTestFile(testPath)
    val tester = KotlinCompletionTester(fixture, JvmPlatforms.jvm8, CompletionType.BASIC, checkLookupElement = {
        SerializabilityChecker.checkLookupElement(it, fixture.project)
    })
    tester.doTest(
        testFile,
        configure = {
            fixture.addClassesMissingInMockJdk18()
            fixture.configureByFile(testFile.name)
        },
        executeTest = { test -> runK2CompletionTest(testFile, cleanUpIdenticalK2File = true, test) },
    )
}
