// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.resolve

import com.intellij.testFramework.common.timeoutRunBlocking
import org.jetbrains.kotlin.idea.resolve.KotlinReferenceResolveTester
import org.jetbrains.kotlin.idea.resolve.configureReferenceResolveInJavaTest
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the reference resolve tests of [KotlinReferenceResolveTester] for references in a Java file to Kotlin source declarations,
 * see [configureReferenceResolveInJavaTest].
 */
abstract class AbstractFirReferenceResolveInJavaTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ path ->
            timeoutRunBlocking(timeout = 2.minutes) {
                configureReferenceResolveInJavaTest(myFixture, File(path))
                KotlinReferenceResolveTester(myFixture).performChecks()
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
