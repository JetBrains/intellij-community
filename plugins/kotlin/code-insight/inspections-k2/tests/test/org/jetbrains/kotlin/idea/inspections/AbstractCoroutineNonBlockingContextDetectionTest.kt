// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.inspections

import com.intellij.codeInspection.blockingCallsDetection.BlockingMethodInNonBlockingContextInspection
import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.testFramework.fixtures.MavenDependencyUtil
import org.jetbrains.kotlin.idea.artifacts.TestKotlinArtifacts
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import java.io.File
import kotlin.io.path.Path

private val ktProjectDescriptor = object : KotlinWithJdkAndRuntimeLightProjectDescriptor(
    listOf(TestKotlinArtifacts.kotlinStdlib), listOf(TestKotlinArtifacts.kotlinStdlibSources)
) {
    override fun configureModule(module: Module, model: ModifiableRootModel) {
        super.configureModule(module, model)
        MavenDependencyUtil.addFromMaven(model, "org.jetbrains.kotlinx:kotlinx-coroutines-core:1.4.2")
        MavenDependencyUtil.addFromMaven(model, "org.jetbrains:annotations:23.0.0")
    }
}

/**
 * Checks the highlighting of [BlockingMethodInNonBlockingContextInspection] in the main file of each test.
 * The `CONSIDER_UNKNOWN_AS_BLOCKING:` and `CONSIDER_SUSPEND_CONTEXT_NON_BLOCKING:` directives of the main file set the inspection options.
 */
abstract class AbstractCoroutineNonBlockingContextDetectionTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = ktProjectDescriptor)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ path ->
            IgnoreTests.runTestIfNotDisabledByFileDirective(Path(path), IgnoreTests.DIRECTIVES.IGNORE_K2) {
                doTest(File(path))
            }
        }, javaClass, testDataFilePath)
    }

    private fun doTest(dataFile: File) {
        val fileName = dataFile.name
        val fileText = dataFile.readText()

        val considerUnknownAsBlocking =
            InTextDirectivesUtils.getPrefixedBoolean(fileText, CONSIDER_UNKNOWN_AS_BLOCKING)
                ?: error("No '$CONSIDER_UNKNOWN_AS_BLOCKING' directive found")

        val considerSuspendContextNonBlocking =
            InTextDirectivesUtils.getPrefixedBoolean(fileText, CONSIDER_SUSPEND_CONTEXT_NON_BLOCKING)
                ?: error("No '$CONSIDER_SUSPEND_CONTEXT_NON_BLOCKING' directive found")

        val inspection = BlockingMethodInNonBlockingContextInspection(considerUnknownAsBlocking, considerSuspendContextNonBlocking)
        fixture.enableInspections(inspection)

        try {
            fixture.configureByFile(fileName)
            fixture.testHighlighting(true, false, false, fileName)
        } finally {
            fixture.disableInspections(inspection)
        }
    }

    companion object {
        private const val CONSIDER_UNKNOWN_AS_BLOCKING: String = "CONSIDER_UNKNOWN_AS_BLOCKING:"
        private const val CONSIDER_SUSPEND_CONTEXT_NON_BLOCKING: String = "CONSIDER_SUSPEND_CONTEXT_NON_BLOCKING:"

        private val projectFixture = kotlinProjectFixture(ktProjectDescriptor)
    }
}
