// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.completion

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.TestIndexingModeSupporter.IndexingMode
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.fixtures.JavaIndexingModeCodeInsightTestFixture
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.completion.test.KotlinCompletionTester
import org.jetbrains.kotlin.idea.test.KotlinLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectDescriptorFromFileDirective
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the K2 basic completion tests of [KotlinCompletionTester] in the dumb mode with an empty index,
 * see [IndexingMode.DUMB_EMPTY_INDEX].
 * A test reads the `.fir` file of the test when it exists. The directives of this file select the descriptor of the test.
 */
abstract class AbstractFirDumbCompletionTest {
    private val lightFixture: LightJavaCodeInsightTestFixture by kotlinLightCodeInsightFixture(projectFixture, descriptorForMainFile = {
        kotlinProjectDescriptorFromFileDirective(k2CompletionTestFile(it), KotlinLightProjectDescriptor.INSTANCE)
    })

    private lateinit var myFixture: JavaCodeInsightTestFixture
    private var indexingModeShutdownToken: IndexingMode.ShutdownToken? = null

    @BeforeEach
    fun enterDumbMode(): Unit = timeoutRunBlocking {
        myFixture = JavaIndexingModeCodeInsightTestFixture.wrapFixture(lightFixture, IndexingMode.DUMB_EMPTY_INDEX)
        withContext(Dispatchers.EDT) {
            indexingModeShutdownToken = IndexingMode.DUMB_EMPTY_INDEX.setUpTest(lightFixture.project, lightFixture.testRootDisposable)
        }
    }

    @AfterEach
    fun exitDumbMode(): Unit = timeoutRunBlocking {
        val token = indexingModeShutdownToken ?: return@timeoutRunBlocking
        withContext(Dispatchers.EDT) {
            IndexingMode.DUMB_EMPTY_INDEX.tearDownTest(lightFixture.project, token)
        }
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
        KotlinCompletionTester(myFixture, JvmPlatforms.unspecifiedJvmPlatform, CompletionType.BASIC).doTest(testFile)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinLightProjectDescriptor.INSTANCE)
    }
}
