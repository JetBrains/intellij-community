// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.highlighting

import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import com.intellij.testFramework.fixtures.LightJavaProject
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.highlighter.KotlinHighlightingMetaInfoTester
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kmp.KMPProjectDescriptorTestUtilities
import org.jetbrains.kotlin.idea.test.kmp.KMPTest
import org.jetbrains.kotlin.idea.test.kmp.KMPTestPlatform
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectDescriptorFromFileDirective
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import java.io.File
import kotlin.io.path.Path

/**
 * The base of the generated highlighting meta-info tests. Each test runs [KotlinHighlightingMetaInfoTester] on [fixture].
 *
 * For a specified [testPlatform], each test gets the descriptor of the platform.
 * Otherwise the file directives of the test select the descriptor, with [defaultDescriptor] as the default.
 * Each test class gets its own project with a module of the descriptor of the class.
 * The `// IGNORE_PLATFORM_<platform>` directive marks a test that must fail on [testPlatform].
 */
abstract class AbstractK2HighlightingMetaInfoTest(
    private val defaultDescriptor: LightProjectDescriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources(),
) : KMPTest {
    override val testPlatform: KMPTestPlatform
        get() = KMPTestPlatform.Unspecified

    protected val fixture: LightJavaCodeInsightTestFixture by kotlinLightCodeInsightFixture(projectFixture, descriptorForMainFile = ::descriptorOf)

    protected open fun highlightingFileNameSuffix(testKtFile: File): String = KotlinHighlightingMetaInfoTester.HIGHLIGHTING_EXTENSION

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        val tester = KotlinHighlightingMetaInfoTester(fixture, testPlatform, ::highlightingFileNameSuffix)
        KotlinTestUtils.runTest({ path ->
            IgnoreTests.runTestIfNotDisabledByFileDirective(Path(path), "// IGNORE_PLATFORM_${testPlatform.directiveName}") {
                tester.doTest(path)
            }
        }, javaClass, testDataFilePath)
    }

    private fun descriptorOf(mainFile: File): LightProjectDescriptor =
        KMPProjectDescriptorTestUtilities.createKMPProjectDescriptor(testPlatform)
            ?: kotlinProjectDescriptorFromFileDirective(mainFile, defaultDescriptor)

    private val classDescriptor: LightProjectDescriptor
        get() = KMPProjectDescriptorTestUtilities.createKMPProjectDescriptor(testPlatform) ?: defaultDescriptor

    companion object {
        /**
         * The project of the test class. The constructor of a subclass and the platform of a generated class select its descriptor,
         * so the fixture reads the descriptor from a new instance of the test class.
         */
        private val projectFixture: TestFixture<LightJavaProject> = testFixture("k2HighlightingMetaInfoProject") { context ->
            val testClass = context.extensionContext.requiredTestClass
            val test = testClass.getDeclaredConstructor().newInstance() as AbstractK2HighlightingMetaInfoTest
            initialized(kotlinProjectFixture(test.classDescriptor).init()) {}
        }
    }
}
