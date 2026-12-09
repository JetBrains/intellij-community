// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.navigation

import com.intellij.openapi.application.EDT
import com.intellij.testFramework.TestIndexingModeSupporter.IndexingMode
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.fixtures.JavaIndexingModeCodeInsightTestFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.navigation.doGotoClassTest
import org.jetbrains.kotlin.idea.navigation.doGotoSymbolTest
import org.jetbrains.kotlin.idea.navigation.gotoByNameExpectedFile
import org.jetbrains.kotlin.idea.test.KotlinIndexingModeTemplate
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinIndexingModeFixture
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.nameWithoutExtension

/**
 * Runs the "Go to Class" and "Go to Symbol" tests in the smart mode and in the dumb mode with a full index.
 * In the dumb mode, a `.dumb.txt` file next to the expected file replaces it.
 * The directives of the test file select the descriptor.
 */
@KotlinIndexingModeTemplate(IndexingMode.SMART, IndexingMode.DUMB_FULL_INDEX)
abstract class AbstractFirGotoTest {
    private val indexingMode by kotlinIndexingModeFixture()
    private val lightFixture by kotlinLightCodeInsightFixture(projectFixture, defaultDescriptor = DESCRIPTOR)

    private lateinit var myFixture: JavaCodeInsightTestFixture
    private var indexingModeShutdownToken: IndexingMode.ShutdownToken? = null

    @BeforeEach
    fun setUpIndexingMode(): Unit = timeoutRunBlocking {
        myFixture = JavaIndexingModeCodeInsightTestFixture.wrapFixture(lightFixture, indexingMode)
        if (indexingMode != IndexingMode.SMART) {
            withContext(Dispatchers.EDT) {
                indexingModeShutdownToken = indexingMode.setUpTest(lightFixture.project, lightFixture.testRootDisposable)
            }
        }
    }

    @AfterEach
    fun tearDownIndexingMode(): Unit = timeoutRunBlocking {
        lightFixture.project.invalidateCaches()
        val token = indexingModeShutdownToken ?: return@timeoutRunBlocking
        withContext(Dispatchers.EDT) {
            indexingMode.tearDownTest(lightFixture.project, token)
        }
    }

    /**
     * Runs [test] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String, test: (String) -> Unit) {
        KotlinTestUtils.runTest({ test(it) }, javaClass, testDataFilePath)
    }

    protected fun doClassTest(path: String) {
        doGotoClassTest(myFixture, path, expectedFile(Path.of(path)))
    }

    protected fun doSymbolTest(path: String) {
        doGotoSymbolTest(myFixture, path, expectedFile(Path.of(path)), ignoreDirective = "IGNORE_K2")
    }

    private fun expectedFile(testPath: Path): Path {
        val expectedFile = gotoByNameExpectedFile(testPath)
        if (indexingMode == IndexingMode.DUMB_FULL_INDEX) {
            expectedFile.parent.resolve("${expectedFile.fileName.nameWithoutExtension}.dumb.txt").takeIf { it.exists() }?.let {
                return it
            }
        }
        return expectedFile
    }

    private companion object {
        val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
