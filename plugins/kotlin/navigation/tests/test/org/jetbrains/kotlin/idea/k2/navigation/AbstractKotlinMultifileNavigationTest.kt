// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.navigation

import org.jetbrains.kotlin.idea.resolve.KotlinReferenceResolveTester
import org.jetbrains.kotlin.idea.resolve.configureReferenceResolveTest
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.test.util.slashedPath
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import java.io.File

/**
 * Runs the reference resolve tests of [KotlinReferenceResolveTester] on all the files of a test data directory.
 * The test data path is the directory, and the main file is `<directory name>.kt`.
 */
abstract class AbstractKotlinMultifileNavigationTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test of the directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ path ->
            val testDirectory = File(path)
            myFixture.testDataPath = testDirectory.slashedPath
            val mainFile = testDirectory.resolve("${testDirectory.name}.kt")
            KotlinReferenceResolveTester(myFixture).doTest(mainFile) {
                myFixture.copyDirectoryToProject("", "")
                configureReferenceResolveTest(myFixture, mainFile)
            }
        }, javaClass, testDataFilePath)
    }

    @AfterEach
    fun invalidateProjectCaches() {
        myFixture.project.invalidateCaches()
    }

    private companion object {
        val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceWithStdlibJdk8()
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
