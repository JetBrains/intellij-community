// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.highlighting

import com.intellij.openapi.Disposable
import com.intellij.openapi.util.registry.Registry
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectDescriptorFromFileDirective
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.BeforeEach
import java.io.File

/**
 * The base of the generated exit point highlighting tests. Each test runs [doCustomHighlightUsageTest] on [fixture].
 * The test adds the Kotlin runtime and the SDK of its descriptor to the module, and removes the runtime after the test.
 */
abstract class AbstractK2HighlightExitPointsTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, defaultDescriptor = DEFAULT_DESCRIPTOR)

    @TestDisposable
    lateinit var disposable: Disposable

    @BeforeEach
    fun enableStdlibDslExitPoints() {
        Registry.get(STDLIB_DSL_EXIT_POINTS_KEY).setValue(true, disposable)
    }

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ path ->
            val sdk = kotlinProjectDescriptorFromFileDirective(File(path), DEFAULT_DESCRIPTOR).sdk!!
            runInEdtAndWait { ConfigLibraryUtil.configureKotlinRuntimeAndSdk(fixture.module, sdk) }
            try {
                doCustomHighlightUsageTest(fixture, path)
            } finally {
                runInEdtAndWait { ConfigLibraryUtil.unConfigureKotlinRuntimeAndSdk(fixture.module, sdk) }
            }
        }, javaClass, testDataFilePath)
    }

    companion object {
        private val DEFAULT_DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DEFAULT_DESCRIPTOR)
    }
}
