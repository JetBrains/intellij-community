// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.core.script.definitions

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.registerExtension
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.core.script.configurations.KotlinScriptService
import org.jetbrains.kotlin.idea.core.script.scriptCodeInsightFixture
import org.jetbrains.kotlin.idea.highlighter.KotlinHighlightingMetaInfoTester
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.junit.jupiter.api.BeforeEach
import kotlin.io.path.Path
import kotlin.script.experimental.intellij.ScriptDefinitionsProvider

/**
 * The base of the generated script highlighting meta-info tests. Each test runs [KotlinHighlightingMetaInfoTester] on [fixture].
 * The tester loads the configuration of each script before the highlighting check.
 * Each test class gets its own project, and each test gets its own module of [scriptCodeInsightFixture].
 */
abstract class AbstractScriptHighlightingMetaInfoTest {
    companion object {
        private val projectFixture = projectFixture(openAfterCreation = true)
    }

    protected val fixture: CodeInsightTestFixture by scriptCodeInsightFixture(projectFixture)

    protected val project: Project
        get() = fixture.project

    @TestDisposable
    lateinit var testRootDisposable: Disposable

    protected open val customDefinitionsProvider: CustomDefinitionProviderForTest? = null

    @BeforeEach
    fun registerCustomDefinitionsProvider() {
        customDefinitionsProvider?.let {
            project.registerExtension(ScriptDefinitionsProvider.EP_NAME, it, testRootDisposable)
        }
    }

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        val tester = KotlinHighlightingMetaInfoTester(fixture, beforeHighlighting = { files ->
            runBlocking {
                files.forEach { KotlinScriptService.getInstance(project).load(it.virtualFile) }
            }
        })
        KotlinTestUtils.runTest({ path ->
            IgnoreTests.runTestIfNotDisabledByFileDirective(
                Path(path),
                disableTestDirective = IgnoreTests.DIRECTIVES.IGNORE_K2,
                additionalFilesExtensions = arrayOf(KotlinHighlightingMetaInfoTester.HIGHLIGHTING_EXTENSION)
            ) {
                tester.doTest(path)
            }
        }, javaClass, testDataFilePath)
    }

    protected open class CustomDefinitionProviderForTest(override val id: String) : ScriptDefinitionsProvider
}
