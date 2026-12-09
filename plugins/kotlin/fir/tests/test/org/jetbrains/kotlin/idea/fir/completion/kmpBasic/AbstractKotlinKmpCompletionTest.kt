// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.completion.kmpBasic

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import com.intellij.testFramework.fixtures.LightJavaProject
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.kotlin.idea.completion.test.KotlinCompletionTester
import org.jetbrains.kotlin.idea.fir.completion.k2CompletionTestFile
import org.jetbrains.kotlin.idea.fir.completion.runK2CompletionTest
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kmp.KMPProjectDescriptorTestUtilities
import org.jetbrains.kotlin.idea.test.kmp.KMPTest
import org.jetbrains.kotlin.idea.test.kmp.KMPTestPlatform
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the K2 basic completion tests of [KotlinCompletionTester] on the module of [testPlatform], see [KMPProjectDescriptorTestUtilities].
 * A test reads the `.fir` file of the test when it exists. A test file with `IGNORE_K2` must fail.
 *
 * The generator writes one class for each platform, with the name of the platform as the prefix of the outer class name.
 * The project of a class gets the descriptor of the platform from this prefix, because the project exists before the test instance.
 */
abstract class AbstractKotlinKmpCompletionTest : KMPTest {
    private val myFixture: LightJavaCodeInsightTestFixture by kotlinLightCodeInsightFixture(projectFixture, descriptorForMainFile = {
        kmpProjectDescriptor(testPlatform)
    })

    @BeforeEach
    fun checkClassPlatform() {
        assertEquals(testPlatform, platformOfGeneratedClass(javaClass), "The platform of the class name")
    }

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ timeoutRunBlocking(timeout = 1.minutes) { doTest(File(it)) } }, javaClass, testDataFilePath)
    }

    private suspend fun doTest(testPath: File) {
        val testFile = k2CompletionTestFile(testPath)
        val tester = KotlinCompletionTester(myFixture, testPlatform.targetPlatform, CompletionType.BASIC)
        tester.doTest(testFile, executeTest = { test -> runK2CompletionTest(testFile, cleanUpIdenticalK2File = true, test) })
    }

    @AfterEach
    fun invalidateProjectCaches() {
        myFixture.project.invalidateCaches()
    }

    companion object {
        private val projectFixture: TestFixture<LightJavaProject> = testFixture("kotlinKmpCompletionProject") { context ->
            val platform = platformOfGeneratedClass(context.extensionContext.requiredTestClass)
            val project = kotlinProjectFixture(kmpProjectDescriptor(platform)).init()
            initialized(project) {}
        }

        private fun kmpProjectDescriptor(platform: KMPTestPlatform): LightProjectDescriptor =
            KMPProjectDescriptorTestUtilities.createKMPProjectDescriptor(platform) ?: error("Unsupported platform $platform")

        private fun platformOfGeneratedClass(testClass: Class<*>): KMPTestPlatform {
            val outerClassName = generateSequence(testClass) { it.enclosingClass }.last().simpleName
            return KMPTestPlatform.entries.single { it.isSpecified && outerClassName.startsWith(it.name) }
        }
    }
}
