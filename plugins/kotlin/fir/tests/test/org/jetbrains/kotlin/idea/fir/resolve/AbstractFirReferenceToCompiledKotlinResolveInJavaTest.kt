// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.resolve

import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.runAllSuspend
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.resolve.KotlinReferenceResolveTester
import org.jetbrains.kotlin.idea.resolve.checkResolvedToCompiledKotlin
import org.jetbrains.kotlin.idea.resolve.compiledKotlinForJavaMockLibraryFacility
import org.jetbrains.kotlin.idea.resolve.getClsExpectedReferences
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the reference resolve tests of [KotlinReferenceResolveTester] for references in a Java file to the declarations of
 * the compiled Kotlin library of [compiledKotlinForJavaMockLibraryFacility]. Each test compiles the library and adds it to the module.
 * The tests compare the resolved elements with the `// CLS_REF:` directives.
 */
abstract class AbstractFirReferenceToCompiledKotlinResolveInJavaTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    private val mockLibraryFacility = compiledKotlinForJavaMockLibraryFacility()

    @BeforeEach
    fun setUpMockLibrary(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
        withContext(Dispatchers.EDT) { mockLibraryFacility.setUp(myFixture.module) }
    }

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ path ->
            timeoutRunBlocking(timeout = 2.minutes) {
                myFixture.configureByFile(File(path).toRelativeString(File(myFixture.testDataPath)))
                KotlinReferenceResolveTester(
                    myFixture,
                    expectedReferences = ::getClsExpectedReferences,
                    checkResolvedTo = ::checkResolvedToCompiledKotlin,
                ).performChecks()
            }
        }, javaClass, testDataFilePath)
    }

    @AfterEach
    fun tearDownMockLibrary(): Unit = timeoutRunBlocking {
        runAllSuspend(
            { myFixture.project.invalidateCaches() },
            { withContext(Dispatchers.EDT) { mockLibraryFacility.tearDown(myFixture.module) } },
        )
    }

    private companion object {
        val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceWithStdlibJdk8()
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
