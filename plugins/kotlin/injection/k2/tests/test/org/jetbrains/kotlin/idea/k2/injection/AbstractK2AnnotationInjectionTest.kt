// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.injection

import com.intellij.openapi.application.readAction
import com.intellij.testFramework.ParsingTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.InjectionTestFixture
import org.intellij.plugins.intelliLang.Configuration
import org.intellij.plugins.intelliLang.inject.config.BaseInjection
import org.intellij.plugins.intelliLang.inject.config.InjectionPlace
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import java.io.File
import kotlin.time.Duration.Companion.seconds

abstract class AbstractK2AnnotationInjectionTest {
    protected val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    @AfterEach
    fun invalidateProjectCaches() {
        myFixture.project.invalidateCaches()
    }

    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(testDataFilePath: String): Unit = timeoutRunBlocking(30.seconds) {
        val testDataFile = File(testDataFilePath)
        val text = testDataFile.readText()
        val checkSyntax = InTextDirectivesUtils.isDirectiveDefined(text, "// CHECK_KOTLIN_SYNTAX")
        val dependencies = InTextDirectivesUtils.findListWithPrefixes(text, "// DEPENDENCY:")
        val injectionsFile = InTextDirectivesUtils.findStringWithPrefixes(text, "// INJECTION_CONFIG:")
        val configuredInjections = injectionsFile?.let {
            File(testDataFile.parentFile, it).readLines().filter { line -> line.isNotBlank() }.map { line ->
                val (supportId, languageId, pattern) = line.split(' ', limit = 3)
                BaseInjection(supportId).apply {
                    injectedLanguageId = languageId
                    setInjectionPlaces(InjectionPlace(compiler.createElementPattern(pattern, injectionsFile), true))
                }
            }
        }.orEmpty()
        val configuration = Configuration.getProjectInstance(myFixture.project)
        configuration.replaceInjections(configuredInjections, emptyList(), true)
        try {
            myFixture.testDataPath = testDataFile.parent
            myFixture.configureByFiles(testDataFile.name, *dependencies.toTypedArray())
            prepareFile(testDataFile)
            checkHighlighting(testDataFile)

            val injections = readAction {
                InjectionTestFixture(myFixture).getAllInjections()
                    .map { (_, file) ->
                        if (checkSyntax && file is KtFile) {
                            ParsingTestUtil.assertNoPsiErrorElements(file)
                        }
                        "${file.language.id}: ${file.text}"
                    }
                    .sorted()
                    .joinToString("\n", postfix = "\n")
            }
            KotlinTestUtils.assertEqualsToFile(File(testDataFilePath + ".injections"), injections)
        } finally {
            configuration.replaceInjections(emptyList(), configuredInjections, true)
        }
    }

    protected open suspend fun prepareFile(testDataFile: File) {}

    protected open fun checkHighlighting(testDataFile: File) {
        myFixture.checkHighlighting(false, false, false)
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
