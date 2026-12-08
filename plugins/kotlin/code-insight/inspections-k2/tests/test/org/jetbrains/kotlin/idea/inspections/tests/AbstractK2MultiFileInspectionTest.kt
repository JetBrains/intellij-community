// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.inspections.tests

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.openapi.project.modules
import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.runInEdtAndGet
import org.jetbrains.kotlin.idea.base.util.getString
import org.jetbrains.kotlin.idea.inspections.runInspection
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.PluginTestCaseBase.addJdk
import org.jetbrains.kotlin.idea.test.PluginTestCaseBase.fullJdk
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import java.io.File

/**
 * Runs a global inspection on the project of the `before` directory of the test, and compares the problems with the `expected.xml` file.
 * The `.test` JSON file of the test names the `k2InspectionClass`, and it can set `withRuntime`, `withFullJdk`, `isMultiModule` and `expectedFixes`.
 * The tests of a class share one project.
 */
abstract class AbstractK2MultiFileInspectionTest {
    private val fixture by kotlinMultiModuleFixture(projectFixture)

    /**
     * Runs the test of the `.test` file [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(path: String) {
        val configFile = File(path)
        val config = JsonParser.parseString(FileUtil.loadFile(configFile, true)) as JsonObject

        val withRuntime = config["withRuntime"]?.asBoolean ?: false
        val withFullJdk = config["withFullJdk"]?.asBoolean ?: false
        val isMultiModule = config["isMultiModule"]?.asBoolean ?: false
        val settings = configFile.resolveSibling("settings.xml").takeIf { it.exists() }?.let(JDOMUtil::load)
        val expectedFixes = config["expectedFixes"]?.asJsonArray?.map { it.asString }

        fixture.doTest(configFile.parent, isMultiModule, compareResults = false) { _, _ ->
            val project = fixture.project
            val presentation = runInEdtAndGet {
                val sdk = if (withFullJdk) fullJdk() else IdeaTestUtil.getMockJdk18()
                addJdk(fixture.heavyFixture.testRootDisposable) { sdk }

                try {
                    if (withRuntime) {
                        project.modules.forEach { module ->
                            ConfigLibraryUtil.configureKotlinRuntimeAndSdk(module, sdk)
                        }
                    }

                    runInspection(
                        Class.forName(config.getString("k2InspectionClass")), project,
                        settings = settings,
                        withTestDir = configFile.parent
                    )
                } finally {
                    if (withRuntime) {
                        project.modules.forEach { module ->
                            ConfigLibraryUtil.unConfigureKotlinRuntimeAndSdk(module, sdk)
                        }
                    }
                }
            }
            if (expectedFixes != null) {
                val actualFixes = presentation.problemDescriptors
                    .flatMap { descriptor -> descriptor.fixes?.map { it.name } ?: emptyList() }
                assertEquals(expectedFixes.sorted(), actualFixes.sorted())
            }
        }
    }

    companion object {
        private val projectFixture = kotlinMultiModuleProjectFixture()
    }
}
